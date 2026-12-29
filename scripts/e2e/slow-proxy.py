#!/usr/bin/env python3
"""A slow line in front of a service: every byte goes through as it is, only no faster than asked, over all
connections together as a home line shares them. Put it in front of object storage (the control plane's
SESSIONS_STORAGE_ENDPOINT) to try a download or an upload on a 25 Mb/s laptop.

    slow-proxy.py PORT HOST:PORT [--down-mbps N] [--up-mbps N]

"Down" is from the service to the client. A direction with no limit is left as fast as it goes. Every 10 s of traffic
it says how much has gone each way.
"""

from __future__ import annotations

import argparse
import asyncio
import time

PIECE = 64 * 1024


class Line:
    """One direction of the line: what has gone, and when the next piece may."""

    def __init__(self, mbps: float | None) -> None:
        self.rate = mbps * 1_000_000 / 8 if mbps else None
        self.free_at = 0.0
        self.carried = 0

    async def carry(self, size: int) -> None:
        self.carried += size
        if self.rate is None:
            return
        now = time.monotonic()
        # Never more than a tenth of a second saved up from a quiet spell.
        self.free_at = max(self.free_at, now - 0.1) + size / self.rate
        if self.free_at > now:
            await asyncio.sleep(self.free_at - now)


async def pipe(reader: asyncio.StreamReader, writer: asyncio.StreamWriter, line: Line) -> None:
    try:
        while piece := await reader.read(PIECE):
            await line.carry(len(piece))
            writer.write(piece)
            await writer.drain()
    except (ConnectionError, OSError):
        pass
    finally:
        writer.close()


async def report(down: Line, up: Line) -> None:
    told = (0, 0)
    while True:
        await asyncio.sleep(10)
        now = (down.carried, up.carried)
        if now != told:
            print(f"{time.strftime('%H:%M:%S')} down {now[0]} bytes, up {now[1]} bytes", flush=True)
            told = now


async def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("port", type=int)
    parser.add_argument("target", help="HOST:PORT")
    parser.add_argument("--down-mbps", type=float)
    parser.add_argument("--up-mbps", type=float)
    args = parser.parse_args()
    host, port = args.target.rsplit(":", 1)
    down, up = Line(args.down_mbps), Line(args.up_mbps)

    async def serve(client_reader: asyncio.StreamReader, client_writer: asyncio.StreamWriter) -> None:
        try:
            reader, writer = await asyncio.open_connection(host, int(port), limit=PIECE)
        except OSError:
            client_writer.close()
            return
        await asyncio.gather(pipe(client_reader, writer, up), pipe(reader, client_writer, down))

    server = await asyncio.start_server(serve, "127.0.0.1", args.port, limit=PIECE)
    async with server:
        await asyncio.gather(server.serve_forever(), report(down, up))


if __name__ == "__main__":
    asyncio.run(main())
