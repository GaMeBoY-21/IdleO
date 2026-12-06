//! `files`, `files show` and `files delete`: what you've uploaded (ADR 0022). An upload is kept after the session that used
//! it, so the same model or data can be another session's input: `--input NAME=ID`.

use jiff::Timestamp;

use crate::api::{UploadDetail, UploadList, UploadResponse};
use crate::brand::BIN_NAME;
use crate::bytes_fmt::format_bytes;
use crate::cli::{FilesArgs, FilesCommand};
use crate::context::Context;
use crate::error::{CliError, Result};
use crate::table::table;
use crate::time::ago;

pub async fn files(ctx: &Context, args: &FilesArgs) -> Result<()> {
    match &args.command {
        None => list(ctx, args.limit).await,
        Some(FilesCommand::Show { id }) => show(ctx, id).await,
        Some(FilesCommand::Delete { id }) => delete(ctx, id).await,
    }
}

async fn list(ctx: &Context, limit: u32) -> Result<()> {
    let list: UploadList = ctx.client.get("/v1/uploads", &[("limit", limit.to_string())]).await?;
    ctx.result(&list, || {
        if list.uploads.is_empty() {
            return format!("You have no files. `{BIN_NAME} run` uploads what you give it with --input.");
        }
        let now = Timestamp::now();
        let rows: Vec<Vec<String>> = list
            .uploads
            .iter()
            .map(|upload| {
                vec![
                    upload.name.clone(),
                    upload.status.to_string(),
                    upload.file_count.to_string(),
                    size(upload.size_bytes),
                    ago(upload.created_at, now),
                    upload.id.to_string(),
                ]
            })
            .collect();
        table(&["NAME", "STATE", "FILES", "SIZE", "UPLOADED", "ID"], &rows)
    });
    Ok(())
}

async fn show(ctx: &Context, id: &str) -> Result<()> {
    let detail: UploadDetail = ctx.client.get(&format!("/v1/uploads/{}", parse(id)?), &[]).await?;
    ctx.result(&detail, || {
        let rows: Vec<Vec<String>> =
            detail.files.iter().map(|file| vec![file.path.clone(), size(file.size_bytes)]).collect();
        format!("{}\n\n{}", describe(&detail.upload), table(&["FILE", "SIZE"], &rows))
    });
    Ok(())
}

fn describe(upload: &UploadResponse) -> String {
    format!(
        "{}: {}, {} in {} file{}. Deleted on {} unless a session uses it.\nUse it: --input NAME={}",
        upload.name,
        upload.status,
        size(upload.size_bytes),
        upload.file_count,
        if upload.file_count == 1 { "" } else { "s" },
        upload.expires_at.strftime("%-d %B %Y"),
        upload.id
    )
}

async fn delete(ctx: &Context, id: &str) -> Result<()> {
    let id = parse(id)?;
    ctx.client.delete(&format!("/v1/uploads/{id}")).await?;
    ctx.say(format!("Deleted {id}."));
    Ok(())
}

fn parse(id: &str) -> Result<uuid::Uuid> {
    id.trim().parse().map_err(|_| CliError::usage(format!("{id:?} isn't a file's id; see `{BIN_NAME} files`")))
}

fn size(bytes: i64) -> String {
    format_bytes(u64::try_from(bytes).unwrap_or(0))
}
