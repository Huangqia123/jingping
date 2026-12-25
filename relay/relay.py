#!/usr/bin/env python3
"""镜屏 3.0 · WebSocket 中继（替代公共 MQTT broker）

一个 200 行的小型发布/订阅中继，协议是纯 JSON 文本帧，跑在标准 WebSocket 上：

  客户端 → 中继
    {"t":"sub",  "id":1, "topics":["dbt/msg/jp-xxx", "dbt/msg/+"]}
    {"t":"unsub","id":2, "topics":["dbt/ctl/jp-xxx"]}
    {"t":"pub",  "topic":"dbt/msg/jp-xxx", "d":"<字符串负载>", "retain":false}
    {"t":"ping"}
  中继 → 客户端
    {"t":"welcome", "cid":"..."}
    {"t":"suback", "id":1, "ok":true}
    {"t":"unsuback","id":2}
    {"t":"msg", "topic":"...", "d":"...", "retain":false}
    {"t":"pong"}

语义对齐原来的 MQTT 用法（只保留镜屏用到的部分）：
  - 主题通配：`+` 匹配一段，`#` 匹配多段
  - retained 消息：每个主题一条，新订阅者立刻收到；空负载 retain 表示清除
  - 发布者如果也订阅了自己发布的主题，同样会收到回显（和 MQTT 3.1.1 一致）

用法：
    python3 relay.py                 # 监听 0.0.0.0:8770
    python3 relay.py --port 8770
    wss://<域名>/ws   （反向代理到 127.0.0.1:8770，需支持 Upgrade）
"""
import argparse
import asyncio
import json
import secrets
import time

try:
    from websockets.asyncio.server import serve as ws_serve
    from websockets.exceptions import ConnectionClosed
except ImportError:  # 老版本 websockets
    from websockets.server import serve as ws_serve  # type: ignore
    from websockets.exceptions import ConnectionClosed  # type: ignore

MAX_FRAME = 8 * 1024 * 1024  # 单帧上限 8MB（手机画面 JPEG 约 150~400KB）

CLIENTS = {}      # ws -> {"subs": set(), "cid": str}
RETAINED = {}     # topic -> payload(str)
STATS = {"conns": 0, "pubs": 0, "delivered": 0, "started": time.time()}


def topic_match(filt: str, topic: str) -> bool:
    """MQTT 风格通配：+ 一段，# 尾部多段。"""
    if filt == topic:
        return True
    f = filt.split("/")
    t = topic.split("/")
    for i, seg in enumerate(f):
        if seg == "#":
            return True
        if i >= len(t):
            return False
        if seg != "+" and seg != t[i]:
            return False
    return len(f) == len(t)


def matches_any(filts, topic) -> bool:
    for f in filts:
        if topic_match(f, topic):
            return True
    return False


async def send_json(ws, obj):
    try:
        await ws.send(json.dumps(obj, ensure_ascii=False, separators=(",", ":")))
    except Exception:
        pass


async def handler(ws):
    cid = "c_" + secrets.token_hex(4)
    cli = {"subs": set(), "cid": cid}
    CLIENTS[ws] = cli
    STATS["conns"] += 1
    await send_json(ws, {"t": "welcome", "cid": cid, "ts": int(time.time() * 1000)})
    try:
        async for raw in ws:
            if isinstance(raw, bytes):
                continue
            try:
                o = json.loads(raw)
            except Exception:
                continue
            if not isinstance(o, dict):
                continue
            t = o.get("t")
            if t == "sub":
                for tp in o.get("topics") or []:
                    if isinstance(tp, str) and tp:
                        cli["subs"].add(tp)
                await send_json(ws, {"t": "suback", "id": o.get("id"), "ok": True})
                # 补发 retained
                for tp, payload in list(RETAINED.items()):
                    if matches_any(cli["subs"], tp):
                        await send_json(ws, {"t": "msg", "topic": tp, "d": payload, "retain": True})
            elif t == "unsub":
                for tp in o.get("topics") or []:
                    cli["subs"].discard(tp)
                await send_json(ws, {"t": "unsuback", "id": o.get("id")})
            elif t == "pub":
                tp = o.get("topic")
                if not isinstance(tp, str) or not tp:
                    continue
                d = o.get("d")
                if d is None:
                    d = ""
                if not isinstance(d, str):
                    d = str(d)
                retain = bool(o.get("retain"))
                STATS["pubs"] += 1
                if retain:
                    if d == "":
                        RETAINED.pop(tp, None)
                    else:
                        RETAINED[tp] = d
                msg = json.dumps({"t": "msg", "topic": tp, "d": d, "retain": False},
                                 ensure_ascii=False, separators=(",", ":"))
                dead = []
                for w, c in CLIENTS.items():
                    if matches_any(c["subs"], tp):
                        try:
                            await w.send(msg)
                            STATS["delivered"] += 1
                        except Exception:
                            dead.append(w)
                for w in dead:
                    CLIENTS.pop(w, None)
            elif t == "ping":
                await send_json(ws, {"t": "pong", "ts": int(time.time() * 1000)})
    except ConnectionClosed:
        pass
    except Exception:
        pass
    finally:
        CLIENTS.pop(ws, None)


def process_request(connection, request):
    """非 /ws 路径给个健康检查文本，方便探测隧道是否通。"""
    path = request.path.split("?")[0]
    if path == "/ws":
        return None
    try:
        body = json.dumps({
            "ok": True, "service": "jingping-relay", "clients": len(CLIENTS),
            "retained": len(RETAINED), "pubs": STATS["pubs"], "delivered": STATS["delivered"],
        }, ensure_ascii=False).encode()
        return connection.respond(200, body.decode() + "\n")
    except Exception:
        return None


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=8770)
    args = ap.parse_args()
    async with ws_serve(handler, args.host, args.port, max_size=MAX_FRAME,
                        ping_interval=20, ping_timeout=20, process_request=process_request):
        print(f"[{time.strftime('%H:%M:%S')}] jingping relay listening on ws://{args.host}:{args.port}/ws", flush=True)
        await asyncio.Future()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass