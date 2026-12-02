# -*- coding: utf-8 -*-
"""P0 环境问答冒烟：确认 18082 能召回分片并返回 clauseNo。"""
import json
import sys
import urllib.request

BASE = "http://127.0.0.1:18082"
USER_ID = 9001


def chat(question):
    body = {"question": question}
    req = urllib.request.Request(
        BASE + "/api/agent/chat",
        data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json; charset=utf-8",
                 "X-User-Id": str(USER_ID)},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main():
    for question in [
        "资产转让什么情况下必须进场交易？",
        "评估报告能用多久？",
        "挂牌价可以低于评估值吗？",
        "公司年会在哪里开？",
    ]:
        r = chat(question)
        print("\nQ:", question)
        print("mode:", r.get("mode"), "conversation:", r.get("conversationId"))
        print("answer:", (r.get("answer") or "")[:180].replace("\n", " "))
        for s in r.get("sources") or []:
            print(" ", s.get("index"), s.get("policy"), s.get("clauseNo"),
                  "chunk", s.get("chunkId"), "score", s.get("score"))


if __name__ == "__main__":
    sys.exit(main())
