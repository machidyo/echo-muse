#!/usr/bin/env python3
"""push のたびに X 投稿の下書きを作り、Slack へ送るスクリプト。

- コミットメッセージ（COMMITS_FILE、1行 = "<短縮ハッシュ><TAB><件名>")を読み、
  Gemini API で X 向けの短い文案を生成する
- Gemini が使えない／失敗した場合は、コミットメッセージ先頭＋定型文の
  フォールバック文案を使う（下書き送信そのものは止めない）
- Slack へは Block Kit で送信する：
    - 投稿文をコードブロックで表示（コピペ・編集用）
    - 今回のコミット一覧
    - X の Web Intent ボタン（投稿文が入力済みの投稿画面が開く）
- 秘密情報は環境変数からのみ受け取る（このファイルには含めない）
"""

import json
import os
import sys
import urllib.parse
import urllib.request

REPO_URL = os.environ.get("REPO_URL", "https://github.com/Kurenai-Taka/echo-muse")
COMMITS_FILE = os.environ.get("COMMITS_FILE", "commits.txt")
SLACK_WEBHOOK_URL = os.environ.get("SLACK_WEBHOOK_URL", "")
GEMINI_API_KEY = os.environ.get("GEMINI_API_KEY", "")
GEMINI_MODEL = os.environ.get("GEMINI_MODEL", "gemini-2.5-flash")
MAX_COMMITS = 20


def read_commits():
    """COMMITS_FILE を読んで (hash, subject) のリストを返す。"""
    try:
        with open(COMMITS_FILE, encoding="utf-8") as f:
            lines = f.read().splitlines()
    except OSError as e:
        print(f"commits file not readable: {e}", file=sys.stderr)
        return []
    commits = []
    for line in lines:
        if not line.strip():
            continue
        if "\t" in line:
            h, s = line.split("\t", 1)
        else:
            h, s = "", line
        commits.append((h.strip(), s.strip()))
    return commits[:MAX_COMMITS]


def fallback_draft(commits):
    """Gemini が使えないときの定型文案。"""
    first = commits[0][1] if commits else "更新がありました"
    return f"echo-muse を更新しました。\n\n{first}"


def gemini_draft(commits):
    """Gemini で文案を生成する。失敗したら None を返す。"""
    if not GEMINI_API_KEY:
        print("GEMINI_API_KEY is not set; using fallback draft.", file=sys.stderr)
        return None
    try:
        from google import genai
    except ImportError as e:
        print(f"google-genai not available: {e}", file=sys.stderr)
        return None

    subjects = "\n".join(f"- {s}" for _, s in commits)
    prompt = f"""あなたは開発者アカウントの SNS 運用担当です。
GitHub リポジトリ「echo-muse」（Echo Show 5 第1世代向けの Muse 音声端末アプリ）へ
push されたコミット一覧をもとに、X（旧 Twitter）投稿用の文案を作成してください。

【制約条件】
- 日本語で 100 文字以内（URL は後で自動付与するため含めないこと）
- 変更内容が伝わる、簡潔で興味を引く文にすること
- 絵文字は 1〜2 個まで
- ハッシュタグは最大 2 個まで
- 前置き（「以下が文案です」など）や Markdown 記法は一切付けず、投稿本文のみを出力すること

【コミット一覧】
{subjects}
"""
    try:
        client = genai.Client(api_key=GEMINI_API_KEY)
        resp = client.models.generate_content(model=GEMINI_MODEL, contents=prompt)
        text = (resp.text or "").strip()
    except Exception as e:  # API 失敗時はフォールバックへ
        print(f"Gemini API failed: {e}", file=sys.stderr)
        return None
    if not text:
        return None
    # 安全弁：長すぎる場合は切る（URL は別途付与される）
    if len(text) > 200:
        text = text[:197] + "…"
    return text


def post_to_slack(payload):
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        SLACK_WEBHOOK_URL,
        data=data,
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        body = resp.read().decode("utf-8", "replace")
    if body.strip() != "ok":
        raise RuntimeError(f"Slack webhook returned unexpected body: {body!r}")


def main():
    if not SLACK_WEBHOOK_URL:
        print("SLACK_WEBHOOK_URL is not set; aborting.", file=sys.stderr)
        return 1

    commits = read_commits()
    if not commits:
        print("No commits collected; nothing to send.")
        return 0

    draft_body = gemini_draft(commits) or fallback_draft(commits)
    tweet_text = f"{draft_body}\n{REPO_URL}"
    intent_url = "https://twitter.com/intent/tweet?text=" + urllib.parse.quote(tweet_text)

    # コードブロック表示用にバッククォートの連続を無害化する
    tweet_for_block = tweet_text.replace("```", "`` `")
    commit_lines = "\n".join(
        f"• `{h}` {s}" if h else f"• {s}" for h, s in commits
    )

    payload = {
        "text": f"📝 X投稿案が生成されました（push）\n```{tweet_for_block}```",
        "blocks": [
            {
                "type": "section",
                "text": {
                    "type": "mrkdwn",
                    "text": "📝 *X投稿案が生成されました*（main への push）\n"
                            "投稿する場合は下のボタンから。編集したい場合はこの文をコピーしてください：\n"
                            f"```{tweet_for_block}```",
                },
            },
            {
                "type": "section",
                "text": {
                    "type": "mrkdwn",
                    "text": f"*今回のコミット*\n{commit_lines}",
                },
            },
            {
                "type": "actions",
                "elements": [
                    {
                        "type": "button",
                        "text": {
                            "type": "plain_text",
                            "text": "Xで投稿画面を開く（自動入力）",
                            "emoji": True,
                        },
                        "url": intent_url,
                        "style": "primary",
                    }
                ],
            },
        ],
    }

    post_to_slack(payload)
    print("Draft sent to Slack.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
