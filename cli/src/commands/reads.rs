//! `credit`, `templates`, `gpus`, `usage` and `notifications`: what you have, what you can run, the GPUs online, what you've
//! run, and what we've told you.

use jiff::Timestamp;

use crate::api::{
    GpuPage, HistoryPage, InboxPage, MonthUsage, ReadRequest, TemplateInputKind, TemplateList, TemplateQuestionKind,
    TemplateResponse, Unread, WalletResponse,
};
use crate::brand::BIN_NAME;
use crate::cli::{CreditArgs, CreditCommand, GpuOrder, GpusArgs, NotificationsArgs, TemplatesArgs, TemplatesCommand};
use crate::context::Context;
use crate::error::{CliError, Result};
use crate::gpu_class::parse_gpu_memory;
use crate::money::{format_money, format_per_hour, parse_money};
use crate::table::table;
use crate::time::ago;

pub async fn credit(ctx: &Context, args: &CreditArgs) -> Result<()> {
    match &args.command {
        None => {
            let wallet: WalletResponse = ctx.client.get("/v1/wallet", &[]).await?;
            ctx.result(&wallet, || {
                format!(
                    "Available  {}\nOn hold    {}\nTotal      {}",
                    format_money(wallet.available_paise, &wallet.currency),
                    format_money(wallet.reserved_paise, &wallet.currency),
                    format_money(wallet.balance_paise, &wallet.currency)
                )
            });
        }
        Some(CreditCommand::History(history)) => {
            let wallet: WalletResponse = ctx.client.get("/v1/wallet", &[]).await?;
            let page: HistoryPage =
                ctx.client.get("/v1/wallet/transactions", &[("limit", history.limit.to_string())]).await?;
            ctx.result(&page, || {
                if page.entries.is_empty() {
                    return "No credit movements yet.".to_owned();
                }
                let now = Timestamp::now();
                let rows: Vec<Vec<String>> = page
                    .entries
                    .iter()
                    .map(|entry| {
                        let sign = if entry.direction == "credit" { "+" } else { "-" };
                        vec![
                            ago(entry.created_at, now),
                            entry.kind.replace('_', " "),
                            format!("{sign}{}", format_money(entry.amount_paise, &wallet.currency)),
                            if entry.reference.type_.starts_with("session") {
                                entry.reference.id.to_string()
                            } else {
                                String::new()
                            },
                        ]
                    })
                    .collect();
                table(&["WHEN", "WHAT", "AMOUNT", "SESSION"], &rows)
            });
        }
    }
    Ok(())
}

pub async fn templates(ctx: &Context, args: &TemplatesArgs) -> Result<()> {
    let list: TemplateList = ctx.client.get("/v1/templates", &[]).await?;
    match &args.command {
        None => ctx.result(&list, || {
            let rows: Vec<Vec<String>> = list
                .templates
                .iter()
                .filter(|template| !is_hidden(&list, template))
                .map(|template| {
                    vec![
                        template.id.clone(),
                        template.name.clone(),
                        template.typical_runtime_seconds.map_or_else(String::new, crate::time::duration),
                        template
                            .default_budget_paise
                            .map_or_else(String::new, |budget| format_money(budget, &template.currency)),
                    ]
                })
                .collect();
            table(&["TEMPLATE", "NAME", "TYPICAL RUN", "USUAL BUDGET"], &rows)
        }),
        Some(TemplatesCommand::Show { id }) => {
            let template = find(&list, id)?;
            ctx.result(template, || describe(template));
        }
    }
    Ok(())
}

/// A hidden service's templates are for support, not for people browsing.
fn is_hidden(list: &TemplateList, template: &TemplateResponse) -> bool {
    list.services.iter().any(|service| service.id == template.service && service.hidden)
}

/// The template with this id.
///
/// # Errors
/// If there's none, naming the ones there are.
pub fn find<'a>(list: &'a TemplateList, id: &str) -> Result<&'a TemplateResponse> {
    list.templates.iter().find(|template| template.id == id).ok_or_else(|| {
        let known: Vec<&str> = list.templates.iter().map(|template| template.id.as_str()).collect();
        CliError::usage(format!("There's no template called {id:?}. The templates are: {}.", known.join(", ")))
    })
}

fn describe(template: &TemplateResponse) -> String {
    let mut out = vec![format!("{}  ({})", template.name, template.id), template.description.clone()];
    if let Some(gets) = &template.you_get {
        out.push(format!("You get: {gets}"));
    }
    out.push(format!("GPU memory: at least {} MB", template.min_vram_mb));
    if let Some(budget) = template.default_budget_paise {
        out.push(format!(
            "Usual budget: {}  (chips: {})",
            format_money(budget, &template.currency),
            template.budget_chips.iter().map(|p| format_money(*p, &template.currency)).collect::<Vec<_>>().join(", ")
        ));
    }
    if !template.inputs.is_empty() {
        out.push("\nInputs (--input NAME=PATH or NAME=https://…):".to_owned());
        for input in &template.inputs {
            let kind = match input.kind {
                TemplateInputKind::Folder => "a folder",
                TemplateInputKind::File => "a file",
            };
            let ways = match (input.upload, input.link) {
                (true, true) => "upload or link",
                (true, false) => "upload",
                (false, _) => "link",
            };
            let required = if input.required { "required" } else { "optional" };
            out.push(format!("  {:<12} {kind}, {ways}, {required}. {}", input.name, input.label));
        }
    }
    let questions: Vec<_> = template.questions.iter().filter(|q| q.kind == TemplateQuestionKind::Preset).collect();
    if !questions.is_empty() {
        out.push("\nQuestions (--preset QUESTION=OPTION):".to_owned());
        for question in questions {
            let options: Vec<&str> = question.options.iter().map(|option| option.id.as_str()).collect();
            let default = question.default_option.as_deref().unwrap_or("");
            out.push(format!(
                "  {:<12} {}: {} (usually {default})",
                question.name.as_deref().unwrap_or(""),
                question.label,
                options.join(" | ")
            ));
        }
    }
    if !template.params.is_empty() {
        out.push("\nParameters (--param NAME=VALUE):".to_owned());
        for param in &template.params {
            out.push(format!("  {:<14} {}, {}", param.name, format!("{:?}", param.type_).to_lowercase(), param.label));
        }
    }
    out.join("\n")
}

/// `gpus`: the GPUs online now (`GET /v1/gpus`), every page of them.
pub async fn gpus(ctx: &Context, args: &GpusArgs) -> Result<()> {
    let mut query = vec![("limit", "100".to_owned())];
    if args.free {
        query.push(("free", "true".to_owned()));
    }
    if let Some(template) = &args.template {
        query.push(("templateId", template.clone()));
    }
    if let Some(model) = &args.model {
        query.push(("model", model.clone()));
    }
    if let Some(size) = &args.gpu_memory {
        query.push(("minGpuMemoryMb", parse_gpu_memory(size).map_err(CliError::usage)?.to_string()));
    }
    if let Some(price) = &args.max_price {
        let wallet: WalletResponse = ctx.client.get("/v1/wallet", &[]).await?;
        let price = parse_money(price, &wallet.currency).map_err(CliError::usage)?;
        query.push(("maxPricePerHour", price.to_string()));
    }
    query.push((
        "sort",
        match args.sort {
            GpuOrder::Best => "best",
            GpuOrder::Price => "price",
            GpuOrder::Fastest => "fastest",
            GpuOrder::Value => "value",
            GpuOrder::Memory => "memory",
            GpuOrder::Reliable => "reliable",
        }
        .to_owned(),
    ));
    let mut page: GpuPage = ctx.client.get("/v1/gpus", &query).await?;
    while let Some(next) = page.next_offset {
        let mut more = query.clone();
        more.push(("offset", next.to_string()));
        let after: GpuPage = ctx.client.get("/v1/gpus", &more).await?;
        page.gpus.extend(after.gpus);
        page.next_offset = after.next_offset;
    }
    ctx.result(&page, || describe_gpus(&page));
    Ok(())
}

fn describe_gpus(page: &GpuPage) -> String {
    if !page.known {
        return "We can't tell just now which GPUs are online. Try again in a moment.".to_owned();
    }
    if page.gpus.is_empty() {
        return if page.online == 0 {
            "No GPU is online right now.".to_owned()
        } else {
            format!("None of the {} online fits that.", page.online)
        };
    }
    let rows: Vec<Vec<String>> = page
        .gpus
        .iter()
        .map(|gpu| {
            vec![
                gpu.model.clone(),
                format!("{} GB", (f64::from(gpu.gpu_memory_mb) / 1024.0).round()),
                format_per_hour(gpu.price_per_hour, &gpu.currency),
                gpu.speed.map_or_else(|| "not measured".to_owned(), |speed| speed.to_string()),
                gpu.reliability.to_string(),
                gpu.state.to_string().replace('-', " "),
                gpu.id.to_string(),
            ]
        })
        .collect();
    format!(
        "{}\n\nRent one: {BIN_NAME} run TEMPLATE --gpu ID --gpu-price PRICE",
        table(&["GPU", "MEMORY", "PRICE", "SPEED", "RELIABILITY", "NOW", "ID"], &rows)
    )
}

pub async fn usage(ctx: &Context) -> Result<()> {
    let month: MonthUsage = ctx.client.get("/v1/usage", &[]).await?;
    ctx.result(&month, || {
        let rows: Vec<Vec<String>> = month
            .days
            .iter()
            .filter(|day| day.minutes > 0 || day.spent_paise != 0)
            .map(|day| {
                vec![day.date.to_string(), day.minutes.to_string(), format_money(day.spent_paise, &month.currency)]
            })
            .collect();
        if rows.is_empty() {
            return format!("Nothing has run in {} yet.", month.month);
        }
        format!(
            "{}\n\n{} in all: {} minutes, {}.",
            table(&["DAY", "MINUTES", "SPENT"], &rows),
            month.month,
            month.minutes,
            format_money(month.spent_paise, &month.currency)
        )
    });
    Ok(())
}

pub async fn notifications(ctx: &Context, args: &NotificationsArgs) -> Result<()> {
    let page: InboxPage = ctx.client.get("/v1/notifications", &[("limit", args.limit.to_string())]).await?;
    ctx.result(&page, || {
        if page.items.is_empty() {
            return "Nothing yet.".to_owned();
        }
        let now = Timestamp::now();
        page.items
            .iter()
            .map(|item| {
                let mark = if item.read { " " } else { "*" };
                format!("{mark} {}  ({})\n  {}", item.title, ago(item.created_at, now), item.body)
            })
            .collect::<Vec<_>>()
            .join("\n\n")
    });
    if let (true, Some(newest)) = (args.read, page.items.first()) {
        let read = ReadRequest { id: None, up_to: Some(newest.id) };
        let left: Unread = ctx.client.post("/v1/notifications/read", &read, None).await?;
        ctx.note(if left.unread == 0 { "All read.".to_owned() } else { format!("{} still unread.", left.unread) });
    }
    Ok(())
}
