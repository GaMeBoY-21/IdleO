//! `run`: uploads the inputs, books, follows the session until it ends, and prints what it cost and what it gave
//!. Ctrl-C during it detaches; it never stops the session.

use std::collections::{BTreeMap, HashMap};
use std::num::{NonZeroU32, NonZeroU64};
use std::time::Duration;

use serde::Serialize;

use crate::api::{
    CreateSessionRequest, Outputs, ParamValue, QuoteResponse, SecretUse, SessionInput, SessionResponse,
    TemplateResponse,
};
use crate::brand::BIN_NAME;
use crate::bytes_fmt::format_bytes;
use crate::cli::{BookingArgs, RunArgs};
use crate::commands::reads::find;
use crate::context::Context;
use crate::error::{CliError, Exit, Result};
use crate::files::{self, fingerprint};
use crate::follow::{Outcome, Show, follow};
use crate::gpu_class::parse_gpu_memory;
use crate::money::{format_money, format_per_hour, parse_money};
use crate::pending::PendingKeys;
use crate::resume::ResumeStore;
use crate::run_args::{InputValue, map_inputs, map_params, map_presets, parse_duration};
use crate::sessions::{exit_for, ran_for, state_words, why_ended};
use crate::table::table;
use crate::time::duration;
use crate::upload::{Uploaded, upload};

/// How many times a booking is tried when the answer doesn't come, always with the same key.
const BOOKING_TRIES: u32 = 3;

pub struct Stores {
    pub resume: ResumeStore,
    pub pending: PendingKeys,
}

#[derive(Serialize)]
struct Finished<'a> {
    session: &'a SessionResponse,
    #[serde(skip_serializing_if = "Option::is_none")]
    outputs: Option<&'a Outputs>,
}

/// A booking ready to send: its inputs are uploaded and its arguments checked against the template.
struct Prepared {
    request: CreateSessionRequest,
    /// What was asked for, which the booking's Idempotency-Key is kept under.
    asked: String,
    uploaded: Vec<Uploaded>,
}

pub async fn run(ctx: &Context, stores: &Stores, args: &RunArgs) -> Result<()> {
    let Prepared { request, asked, uploaded } = prepare(ctx, stores, &args.booking).await?;
    let session = book(ctx, stores, &request, &asked, &uploaded).await?;
    ctx.say(format!(
        "Booked {}. It can cost at most {}.",
        session.id,
        format_money(i64::try_from(request.max_spend_paise.get()).unwrap_or(i64::MAX), &session.currency)
    ));
    if args.detach {
        ctx.result(&session, || format!("{}\nFollow it: {BIN_NAME} logs {} -f", session.id, session.id));
        return Ok(());
    }
    let id = session.id.to_string();
    match follow(ctx, &id, Show { logs: true }).await? {
        Outcome::Detached => Ok(()),
        Outcome::Settled(settled) => finish(ctx, &settled).await,
    }
}

/// `quote`: what booking exactly this would hold and cost now (`POST /v1/session-quotes`, the same check as booking). It
/// reserves nothing. Files on this computer are uploaded first, since the check reads them; `run` with the same files then
/// uses that upload instead of sending them again.
pub async fn quote(ctx: &Context, stores: &Stores, args: &BookingArgs) -> Result<()> {
    let prepared = prepare(ctx, stores, args).await?;
    let quote: QuoteResponse = ctx.client.post("/v1/session-quotes", &prepared.request, None).await?;
    let cap = i64::try_from(prepared.request.max_spend_paise.get()).unwrap_or(i64::MAX);
    ctx.result(&quote, || describe_quote(&quote, cap));
    Ok(())
}

/// The hold is what's set aside to start; `cap`, the spending cap, is the most it can cost.
fn describe_quote(quote: &QuoteResponse, cap: i64) -> String {
    let money = |minor| format_money(minor, &quote.currency);
    let per_hour = |minor| format_per_hour(minor, &quote.currency);
    let mut lines = vec![
        format!("It would hold {} to start, and can cost at most {}.", money(quote.hold_paise), money(cap)),
        match (&quote.price_per_hour, quote.hosts_fit_now) {
            (Some(price), fit) if fit > 0 => format!(
                "{fit} GPU{} fit now, at {}.",
                if fit == 1 { "" } else { "s" },
                if price.min == price.max {
                    per_hour(price.min)
                } else {
                    format!("{}–{}", per_hour(price.min), per_hour(price.max))
                }
            ),
            _ => format!("No GPU that fits is free right now. `{BIN_NAME} gpus` shows what is."),
        },
    ];
    if !quote.gpu_models.is_empty() {
        lines.push(format!("They are: {}.", quote.gpu_models.join(", ")));
    }
    if let Some(memory) = &quote.job_memory_mb {
        let gb = |mb: i32| (f64::from(mb) / 1024.0).round();
        let (least, most) = (gb(memory.min), gb(memory.max));
        let how_much = if (least - most).abs() < 0.5 { format!("{most}") } else { format!("{least} to {most}") };
        lines.push(format!("Your job would get {how_much} GB of memory there."));
    }
    lines.push(if quote.enough_credit {
        format!("You have {} available, which is enough.", money(quote.available_paise))
    } else {
        format!(
            "You have {} available: {} short. See Credit in the web app.",
            money(quote.available_paise),
            money(quote.hold_paise - quote.available_paise)
        )
    });
    lines.join("\n")
}

async fn prepare(ctx: &Context, stores: &Stores, args: &BookingArgs) -> Result<Prepared> {
    ctx.client.require_key()?;
    let list: crate::api::TemplateList = ctx.client.get("/v1/templates", &[]).await?;
    let template = find(&list, &args.template)?;
    let inputs = map_inputs(&args.input, &template.inputs)?;
    let params = map_params(&args.param, &template.params)?;
    let presets = map_presets(&args.preset, &template.questions)?;
    let shape = Shape::of(args, template)?;
    let image_id = image_for(args, template)?;
    // The booking's Idempotency-Key comes from what was asked for, never from the upload ids, which a re-run could
    // change: the same command after a lost answer finds the same key, so it never books twice.
    let mut asked = asked_for(&template.id, &inputs, &params, &presets, &shape)?;
    if let Some(image) = image_id {
        // The renter's own image is part of what was asked for; without one the key is as it always was.
        asked = format!("{asked}|image={image}");
    }
    let picked = picked_gpu(args, template)?;
    if let Some((id, price)) = &picked {
        // Another laptop, or another price for it, is another booking.
        asked = format!("{asked}|gpu={id}@{price}");
    }
    if let Some(chosen) = args.if_lost {
        asked = format!("{asked}|if_lost={chosen:?}");
    }
    if args.restartable {
        if args.if_lost == Some(crate::cli::IfLost::Stop) {
            return Err(CliError::usage("--restartable starts the job again and --if-lost stop never does: say one"));
        }
        asked = format!("{asked}|restartable");
    }

    let secrets = secrets(args)?;
    for secret in &secrets {
        asked = format!("{asked}|secret={}:{}", secret.name.as_str(), secret.variable == Some(true));
    }

    // Uploads first: each folder or file once, in the order the template names its inputs.
    let mut given: HashMap<String, SessionInput> = HashMap::new();
    let mut uploaded = Vec::new();
    for input in &template.inputs {
        match inputs.get(&input.name) {
            Some(InputValue::Url(url)) => {
                given.insert(input.name.clone(), SessionInput { upload_id: None, url: Some(url.clone()) });
            }
            Some(InputValue::Uploaded(id)) => {
                given.insert(input.name.clone(), SessionInput { upload_id: Some(*id), url: None });
            }
            Some(InputValue::Path(path)) => {
                let done = upload(ctx, &stores.resume, path, &input.name).await?;
                given.insert(input.name.clone(), SessionInput { upload_id: Some(done.id), url: None });
                uploaded.push(done);
            }
            None => {}
        }
    }

    let request = CreateSessionRequest {
        template_id: template
            .id
            .as_str()
            .try_into()
            .map_err(|_| CliError::failed("the API sent a template id this version can't use"))?,
        inputs: Some(given),
        params: Some(params.into_iter().collect::<HashMap<String, ParamValue>>()),
        presets: Some(presets.into_iter().collect()),
        max_spend_paise: shape.max_spend,
        max_price_paise_per_min: None,
        max_price_per_hour: shape.max_price,
        hosts_in: None,
        fx_quote_id: None,
        max_runtime_seconds: shape.max_runtime,
        vram_needed_mb: shape.vram_mb,
        image_id,
        internet: internet(args),
        secrets: (!secrets.is_empty()).then_some(secrets),
        gpu: picked.as_ref().map(|(id, _)| *id),
        gpu_price_per_hour: picked.map(|(_, price)| price),
        if_lost: args.if_lost.map(|chosen| match chosen {
            crate::cli::IfLost::Move => crate::api::CreateSessionRequestIfLost::Move,
            crate::cli::IfLost::Stop => crate::api::CreateSessionRequestIfLost::Stop,
        }),
        restartable: args.restartable.then_some(true),
    };
    Ok(Prepared { request, asked, uploaded })
}

/// The GPU the renter picked (ADR 0087) and the price they saw for it, an hour: `--gpu` and `--gpu-price`.
fn picked_gpu(args: &BookingArgs, template: &TemplateResponse) -> Result<Option<(uuid::Uuid, NonZeroU64)>> {
    let (Some(id), Some(price)) = (&args.gpu, &args.gpu_price) else {
        return Ok(None);
    };
    let id =
        id.trim().parse().map_err(|_| CliError::usage(format!("{id:?} isn't a GPU's id; see `{BIN_NAME} gpus`")))?;
    let price = u64::try_from(parse_money(price, &template.currency).map_err(CliError::usage)?)
        .ok()
        .and_then(NonZeroU64::new)
        .ok_or_else(|| CliError::usage("--gpu-price must be more than nothing an hour"))?;
    Ok(Some((id, price)))
}

/// What the job reaches (ADR 0081), from `--internet` and `--allow-site`; left out, the server's default list. The server
/// checks the names.
fn internet(args: &BookingArgs) -> Option<crate::api::Internet> {
    if args.internet.is_none() && args.allow_site.is_empty() {
        return None;
    }
    Some(crate::api::Internet {
        mode: args.internet.map(|chosen| match chosen {
            crate::cli::Internet::Packages => crate::api::InternetMode::Packages,
            crate::cli::Internet::None => crate::api::InternetMode::None,
        }),
        sites: (!args.allow_site.is_empty()).then(|| args.allow_site.clone()),
    })
}

/// The saved secrets the job gets (ADR 0088), by name, from `--secret` and `--secret-variable`: a name given to both is a
/// variable. The server checks the names; no value ever passes through here.
fn secrets(args: &BookingArgs) -> Result<Vec<SecretUse>> {
    let variables = args.secret_variable.iter().map(|name| (name, true));
    let files = args.secret.iter().filter(|name| !args.secret_variable.contains(name)).map(|name| (name, false));
    variables
        .chain(files)
        .map(|(name, variable)| {
            let name = name.as_str().try_into().map_err(|_| {
                CliError::usage("--secret takes the name of a secret you saved in the web app, such as HF_TOKEN")
            })?;
            Ok(SecretUse { name, variable: Some(variable) })
        })
        .collect()
}

/// The renter's own image for a template that runs one (ADR 0042), from `--image`; none for any other.
fn image_for(args: &BookingArgs, template: &TemplateResponse) -> Result<Option<uuid::Uuid>> {
    match (&args.image, template.own_image) {
        (Some(id), true) => id
            .trim()
            .parse()
            .map(Some)
            .map_err(|_| CliError::usage(format!("{id:?} isn't an image id; see `{BIN_NAME} images`"))),
        (None, true) => Err(CliError::usage(format!(
            "{} runs your own image: check one with `{BIN_NAME} images submit REFERENCE --wait`, then give --image ID",
            template.id
        ))),
        (Some(_), false) => Err(CliError::usage(format!("{} runs its own image; leave out --image", template.id))),
        (None, false) => Ok(None),
    }
}

/// The numbers a booking carries, worked out from the flags and the template.
pub struct Shape {
    max_spend: NonZeroU64,
    max_price: Option<NonZeroU64>,
    max_runtime: Option<NonZeroU32>,
    vram_mb: Option<NonZeroU32>,
}

impl Shape {
    fn of(args: &BookingArgs, template: &TemplateResponse) -> Result<Self> {
        let spend = match &args.max_spend {
            Some(text) => parse_money(text, &template.currency).map_err(CliError::usage)?,
            None => template.default_budget_paise.ok_or_else(|| {
                CliError::usage("this template has no usual budget; give one with --max-spend AMOUNT")
            })?,
        };
        let max_spend = u64::try_from(spend)
            .ok()
            .and_then(NonZeroU64::new)
            .ok_or_else(|| CliError::usage("--max-spend must be more than nothing"))?;
        // The most a person will pay an hour.
        let max_price = match &args.max_price {
            Some(text) => {
                let per_hour = parse_money(text, &template.currency).map_err(CliError::usage)?;
                Some(
                    u64::try_from(per_hour)
                        .ok()
                        .and_then(NonZeroU64::new)
                        .ok_or_else(|| CliError::usage("--max-price must be more than nothing an hour"))?,
                )
            }
            None => None,
        };
        let max_runtime = match &args.max_runtime {
            Some(text) => Some(
                NonZeroU32::new(parse_duration(text).map_err(CliError::usage)?).expect("parse_duration is never zero"),
            ),
            None => None,
        };
        let vram_mb = match &args.gpu_memory {
            Some(text) => {
                let mb = parse_gpu_memory(text).map_err(CliError::usage)?;
                NonZeroU32::new(mb.max(u32::try_from(template.min_vram_mb).unwrap_or(0)))
            }
            None => None,
        };
        Ok(Self { max_spend, max_price, max_runtime, vram_mb })
    }
}

/// What the renter asked for, as text: the template, each input (a file or folder by its place on this computer and
/// its files' paths, sizes and modification times, a link by its URL), the parameters, the answers and the limits.
/// The same command over the same files gives the same text, whatever upload ids a run gets.
///
/// # Errors
/// If an input's files can't be read.
pub fn asked_for(
    template: &str,
    inputs: &BTreeMap<String, InputValue>,
    params: &BTreeMap<String, ParamValue>,
    presets: &BTreeMap<String, String>,
    shape: &Shape,
) -> Result<String> {
    let mut given = BTreeMap::new();
    for (name, value) in inputs {
        let described = match value {
            InputValue::Url(url) => serde_json::json!({ "url": url }),
            InputValue::Uploaded(id) => serde_json::json!({ "upload": id }),
            InputValue::Path(path) => {
                let (root, files) = files::collect(path)?;
                let place = std::fs::canonicalize(path).unwrap_or_else(|_| path.clone());
                serde_json::json!({ "path": place.display().to_string(), "files": fingerprint(&root, &files) })
            }
        };
        given.insert(name.clone(), described);
    }
    let text = serde_json::json!({
        "template": template,
        "inputs": given,
        "params": params,
        "presets": presets,
        "maxSpendPaise": shape.max_spend,
        "maxPricePerHour": shape.max_price,
        "maxRuntimeSeconds": shape.max_runtime,
        "vramNeededMb": shape.vram_mb,
    });
    Ok(text.to_string())
}

/// `POST /v1/sessions`, keeping its Idempotency-Key, from what was `asked` for, until the API answers, and trying
/// again with the same key when no answer comes, or when another of the person's bookings was being made just then. Once the API has answered, the uploads' records are let go too.
async fn book(
    ctx: &Context,
    stores: &Stores,
    request: &CreateSessionRequest,
    asked: &str,
    uploaded: &[Uploaded],
) -> Result<SessionResponse> {
    let key = stores.pending.key_for(asked);
    let answered = || {
        stores.pending.answered(asked);
        for done in uploaded {
            stores.resume.forget(&done.fingerprint);
        }
    };
    let mut tries = 0;
    loop {
        tries += 1;
        match ctx.client.post::<_, SessionResponse>("/v1/sessions", request, Some(&key)).await {
            Ok(session) => {
                answered();
                return Ok(session);
            }
            Err(error) if error.exit == Exit::Network || error.problem.as_deref() == Some("server-error") => {
                if tries >= BOOKING_TRIES {
                    return Err(CliError::new(
                        error.exit,
                        format!(
                            "{error}\nThe booking may or may not have gone through. Run the same command again: it won't book twice."
                        ),
                    ));
                }
                tokio::time::sleep(Duration::from_secs(u64::from(tries) * 2)).await;
            }
            Err(error) => match crate::client::soon_again(&error) {
                Some(wait) if tries < BOOKING_TRIES => tokio::time::sleep(wait).await,
                _ => {
                    // The API's answer is final: the key has done its job.
                    answered();
                    return Err(error);
                }
            },
        }
    }
}

async fn finish(ctx: &Context, session: &SessionResponse) -> Result<()> {
    let outputs: Option<Outputs> = if matches!(session.state.as_str(), "COMPLETED" | "FAILED") {
        ctx.client.get(&format!("/v1/sessions/{}/outputs", session.id), &[]).await.ok()
    } else {
        None
    };
    let json = Finished { session, outputs: outputs.as_ref() };
    ctx.result(&json, || summary(session, outputs.as_ref()));
    match exit_for(session) {
        Exit::Success => Ok(()),
        exit => Err(CliError::new(exit, String::new())),
    }
}

fn summary(session: &SessionResponse, outputs: Option<&Outputs>) -> String {
    let mut lines = vec![format!("\nFinished: {}.", state_words(&session.state))];
    if let Some(seconds) = ran_for(session, jiff::Timestamp::now()) {
        lines.push(format!("Ran for {}.", duration(seconds)));
    }
    lines.push(format!("Charged {}.", format_money(session.charged_paise, &session.currency)));
    if let Some(why) = why_ended(session) {
        lines.push(why);
    }
    if let Some(outputs) = outputs {
        if outputs.files.is_empty() {
            lines.push("No output files were saved.".to_owned());
        } else {
            let rows: Vec<Vec<String>> = outputs
                .files
                .iter()
                .map(|file| vec![file.path.clone(), format_bytes(u64::try_from(file.size_bytes).unwrap_or(0))])
                .collect();
            lines.push(format!(
                "\n{}\n\nDownload them: {BIN_NAME} outputs {} --download ./out",
                table(&["OUTPUT", "SIZE"], &rows),
                session.id
            ));
        }
    }
    lines.join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn shape(max_spend: u64) -> Shape {
        Shape { max_spend: NonZeroU64::new(max_spend).unwrap(), max_price: None, max_runtime: None, vram_mb: None }
    }

    fn model(dir: &std::path::Path) -> std::path::PathBuf {
        let model = dir.join("my-model");
        std::fs::create_dir_all(&model).unwrap();
        std::fs::write(model.join("config.json"), "{}").unwrap();
        std::fs::write(model.join("weights.bin"), vec![0_u8; 64]).unwrap();
        model
    }

    fn asked(inputs: &BTreeMap<String, InputValue>, epochs: i64, spend: u64) -> String {
        let params = BTreeMap::from([("epochs".to_owned(), ParamValue::Integer(epochs))]);
        let presets = BTreeMap::from([("thoroughness".to_owned(), "standard".to_owned())]);
        asked_for("fine-tune-simulated", inputs, &params, &presets, &shape(spend)).unwrap()
    }

    #[test]
    fn the_same_command_over_the_same_files_asks_for_the_same_thing() {
        let dir = tempfile::tempdir().unwrap();
        let inputs = BTreeMap::from([
            ("model".to_owned(), InputValue::Path(model(dir.path()))),
            ("data".to_owned(), InputValue::Url("https://example.com/train.jsonl".to_owned())),
        ]);
        // A second run has new upload ids, but the same request: the key can't depend on them, and it doesn't.
        assert_eq!(asked(&inputs, 2, 20_000), asked(&inputs, 2, 20_000));
        let keys = crate::pending::PendingKeys::new(dir.path());
        assert_eq!(keys.key_for(&asked(&inputs, 2, 20_000)), keys.key_for(&asked(&inputs, 2, 20_000)));
    }

    #[test]
    fn a_quote_says_the_hold_what_fits_and_whether_the_credit_does() {
        let mut quote = QuoteResponse {
            available_paise: 5_000,
            ceiling_paise_per_min: 20,
            enough_credit: false,
            hold_paise: 12_000,
            hosts_fit_now: 2,
            price_paise_per_min: Some(crate::api::PriceRange { min: 12, max: 18 }),
            price_per_hour: Some(crate::api::HourlyRange { min: 720, max: 1_080 }),
            ceiling_per_hour: 1_200,
            currency: "INR".to_owned(),
            conversion: None,
            vram_needed_mb: 8_192,
            job_memory_mb: None,
            arriving: None,
            gpu_models: vec!["NVIDIA GeForce RTX 4060 Laptop GPU".to_owned()],
        };
        assert_eq!(
            describe_quote(&quote, 50_000),
            "It would hold ₹120.00 to start, and can cost at most ₹500.00.\n2 GPUs fit now, at ₹7.20/h–₹10.80/h.\nThey are: NVIDIA GeForce RTX 4060 Laptop GPU.\nYou have ₹50.00 available: ₹70.00 short. See Credit in the web app."
        );
        quote.hosts_fit_now = 0;
        quote.price_per_hour = None;
        quote.enough_credit = true;
        assert!(describe_quote(&quote, 50_000).contains("No GPU that fits is free right now."));
    }

    #[test]
    fn anything_else_asked_for_is_another_booking() {
        let dir = tempfile::tempdir().unwrap();
        let folder = model(dir.path());
        let inputs = BTreeMap::from([("model".to_owned(), InputValue::Path(folder.clone()))]);
        let first = asked(&inputs, 2, 20_000);
        assert_ne!(asked(&inputs, 3, 20_000), first, "another parameter");
        assert_ne!(asked(&inputs, 2, 30_000), first, "another budget");
        let linked = BTreeMap::from([("model".to_owned(), InputValue::Url("https://example.com/m".to_owned()))]);
        assert_ne!(asked(&linked, 2, 20_000), first, "a link instead of the folder");
        // An edited file is another file: its size changes the fingerprint, and so the booking.
        std::fs::write(folder.join("weights.bin"), vec![1_u8; 65]).unwrap();
        assert_ne!(asked(&inputs, 2, 20_000), first, "an edited file");
    }
}
