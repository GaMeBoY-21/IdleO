//! `rate`, `report` and `reports`: what to say about a session once it has ended (ADR 0028).

use jiff::Timestamp;

use crate::api::{CreateDisputeRequest, DisputePage, DisputeResponse, RatingRequest, SessionRating, WalletResponse};
use crate::brand::BIN_NAME;
use crate::cli::{PageArgs, RateArgs, ReportArgs};
use crate::context::Context;
use crate::error::{CliError, Result};
use crate::money::format_money;
use crate::sessions::parse_id;
use crate::table::table;
use crate::time::ago;

pub async fn rate(ctx: &Context, args: &RateArgs) -> Result<()> {
    let id = parse_id(&args.id)?;
    let request = RatingRequest {
        stars: std::num::NonZeroU32::new(args.stars.into())
            .ok_or_else(|| CliError::usage("a rating is from 1 to 5 stars"))?,
        comment: args
            .comment
            .clone()
            .map(TryInto::try_into)
            .transpose()
            .map_err(|_| CliError::usage("a comment is at most 500 characters"))?,
        // None keeps the tags it had that still fit the stars; a tag of the wrong kind is the server's `invalid`.
        tags: if args.tags.is_empty() {
            None
        } else {
            Some(
                args.tags
                    .iter()
                    .map(|tag| tag.code().parse())
                    .collect::<std::result::Result<Vec<_>, _>>()
                    .map_err(|_| CliError::usage("that tag isn't one of the quick tags"))?,
            )
        },
    };
    let rating: SessionRating = ctx.client.post(&format!("/v1/sessions/{id}/rating"), &request, None).await?;
    ctx.result(&rating, || {
        let until = rating.rateable_until.map_or_else(String::new, |until| {
            format!(" You can change it until {}.", until.strftime("%-d %B, %H:%M UTC"))
        });
        format!("Rated {} of 5.{until}", args.stars)
    });
    Ok(())
}

pub async fn report(ctx: &Context, args: &ReportArgs) -> Result<()> {
    let request = CreateDisputeRequest {
        session_id: parse_id(&args.id)?,
        reason: args.reason.code().try_into().map_err(|_| CliError::usage("a report needs a reason"))?,
        details: args
            .details
            .clone()
            .map(TryInto::try_into)
            .transpose()
            .map_err(|_| CliError::usage("the details are at most 2,000 characters"))?,
    };
    // A session is reported once, so a second send after a lost answer is refused, never a second report.
    let key = uuid::Uuid::now_v7().to_string();
    let report: DisputeResponse = ctx.client.post("/v1/disputes", &request, Some(&key)).await?;
    ctx.result(&report, || {
        format!("Reported. We'll look into it and write to you; `{BIN_NAME} reports` shows our answer.")
    });
    Ok(())
}

pub async fn reports(ctx: &Context, args: &PageArgs) -> Result<()> {
    let wallet: WalletResponse = ctx.client.get("/v1/wallet", &[]).await?;
    let page: DisputePage = ctx.client.get("/v1/disputes", &[("limit", args.limit.to_string())]).await?;
    ctx.result(&page, || {
        if page.disputes.is_empty() {
            return "You haven't reported anything.".to_owned();
        }
        let now = Timestamp::now();
        let rows: Vec<Vec<String>> = page
            .disputes
            .iter()
            .map(|report| {
                vec![
                    report.session_id.to_string(),
                    report.reason.replace('_', " "),
                    ago(report.created_at, now),
                    outcome(report, &wallet.currency),
                ]
            })
            .collect();
        table(&["SESSION", "REASON", "REPORTED", "OUR ANSWER"], &rows)
    });
    Ok(())
}

fn outcome(report: &DisputeResponse, currency: &str) -> String {
    let why = report.resolution_reason.as_deref().unwrap_or_default();
    match (report.state.as_str(), report.refund_paise) {
        ("open", _) => "we're looking into it".to_owned(),
        (_, Some(refund)) => format!("{} given back. {why}", format_money(refund, currency)).trim_end().to_owned(),
        _ => format!("nothing given back. {why}").trim_end().to_owned(),
    }
}
