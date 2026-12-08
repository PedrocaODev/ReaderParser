#!/usr/bin/env python3
"""Allow-list HTTPS CONNECT proxy on a Unix socket for the River sandbox.

Usage: python3 -I egress-proxy.py <socket-path> <log-path> <host[:port]>...

The proxy runs on the host, outside the sandbox. The sandbox has no network;
its only egress is this socket (bridged to 127.0.0.1:3128 inside the sandbox).
The proxy accepts only "CONNECT host:port" for the allow-listed hosts, then
relays the TLS bytes unchanged. Every other request gets HTTP 403. The log
records each ALLOW and DENY decision, one line per connection.
"""

import asyncio
import datetime
import os
import re
import sys

MAX_HEADER_BYTES = 8192
PORT = re.compile(r"[0-9]{1,5}")


def parse_allow(items):
    allowed = set()
    for item in items:
        host, _, port = item.partition(":")
        allowed.add((host.lower(), int(port or 443)))
    return allowed


async def relay(reader, writer):
    try:
        while data := await reader.read(65536):
            writer.write(data)
            await writer.drain()
    except (ConnectionError, asyncio.CancelledError):
        pass
    finally:
        writer.close()


def make_handler(allowed, log):
    def record(decision, target):
        stamp = datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds")
        log.write(f"{stamp} {decision} {target}\n")
        log.flush()

    async def handle(client_reader, client_writer):
        try:
            head = await client_reader.readuntil(b"\r\n\r\n")
        except (asyncio.IncompleteReadError, asyncio.LimitOverrunError, ConnectionError):
            client_writer.close()
            return
        request_line = head.split(b"\r\n", 1)[0].decode("latin-1")
        parts = request_line.split()
        target = parts[1] if len(parts) >= 2 else "?"
        host, _, port = target.rpartition(":")
        ok = (
            len(parts) == 3
            and parts[0].upper() == "CONNECT"
            and PORT.fullmatch(port) is not None
            and (host.lower(), int(port)) in allowed
        )
        if not ok:
            record("DENY", f"{parts[0] if parts else '?'} {target}")
            client_writer.write(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n")
            await client_writer.drain()
            client_writer.close()
            return
        try:
            upstream_reader, upstream_writer = await asyncio.open_connection(host, int(port))
        except OSError as exc:
            record("FAIL", f"{target} {exc}")
            client_writer.write(b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
            await client_writer.drain()
            client_writer.close()
            return
        record("ALLOW", target)
        client_writer.write(b"HTTP/1.1 200 Connection Established\r\n\r\n")
        await client_writer.drain()
        await asyncio.gather(
            relay(client_reader, upstream_writer),
            relay(upstream_reader, client_writer),
        )

    return handle


async def main(argv):
    if len(argv) < 4:
        print("usage: egress-proxy.py <socket-path> <log-path> <host[:port]>...", file=sys.stderr)
        return 2
    socket_path, log_path = argv[1], argv[2]
    allowed = parse_allow(argv[3:])
    if os.path.exists(socket_path):
        os.unlink(socket_path)
    with open(log_path, "a", encoding="utf-8") as log:
        server = await asyncio.start_unix_server(
            make_handler(allowed, log), path=socket_path, limit=MAX_HEADER_BYTES
        )
        os.chmod(socket_path, 0o600)
        async with server:
            await server.serve_forever()
    return 0


if __name__ == "__main__":
    try:
        sys.exit(asyncio.run(main(sys.argv)))
    except KeyboardInterrupt:
        sys.exit(0)
