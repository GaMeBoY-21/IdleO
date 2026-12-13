//! A session's logs: read in pages from `GET /v1/sessions/{id}/logs`, each page after the cursor the last one gave,
//! so a log is never read twice and a reader that starts late sees the whole of it. Every read counts against the log
//! reads' own limit (120 a minute, ADR 0025), so a page that isn't full ends the read: there's nothing more yet.

use crate::api::{LogChunk, SessionLogPage};
use crate::client::Client;
use crate::context::Context;
use crate::error::Result;

const PAGE: u32 = 100;

pub struct LogReader<'a> {
    client: &'a Client,
    path: String,
    cursor: Option<String>,
    complete: bool,
}

impl<'a> LogReader<'a> {
    #[must_use]
    pub fn new(client: &'a Client, session_id: &str) -> Self {
        Self { client, path: format!("/v1/sessions/{session_id}/logs"), cursor: None, complete: false }
    }

    /// Prints every chunk there is now, then says whether the log is complete (the session is settled, and it's all
    /// been read).
    ///
    /// # Errors
    /// If the API can't be reached or refuses.
    pub async fn read(&mut self, ctx: &Context) -> Result<bool> {
        self.each(|chunk| ctx.log(&chunk.text)).await
    }

    /// Every chunk there is now, for a script (`--json`), and whether the log is complete.
    ///
    /// # Errors
    /// If the API can't be reached or refuses.
    pub async fn all(&mut self) -> Result<SessionLogPage> {
        let mut chunks = Vec::new();
        let complete = self.each(|chunk| chunks.push(chunk.clone())).await?;
        Ok(SessionLogPage { chunks, complete, next_cursor: self.cursor.clone() })
    }

    async fn each(&mut self, mut take: impl FnMut(&LogChunk)) -> Result<bool> {
        while !self.complete {
            let mut query = vec![("limit", PAGE.to_string())];
            if let Some(cursor) = &self.cursor {
                query.push(("cursor", cursor.clone()));
            }
            let page: SessionLogPage = self.client.get(&self.path, &query).await?;
            for chunk in &page.chunks {
                take(chunk);
            }
            self.complete = page.complete;
            let more = page.chunks.len() >= PAGE as usize;
            if page.next_cursor.is_some() {
                self.cursor = page.next_cursor;
            }
            if !more {
                break;
            }
        }
        Ok(self.complete)
    }
}
