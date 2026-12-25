# CLAUDE.md

共通の指示は `AGENTS.md` が正本。ここには Claude Code 固有の差分だけを書く。

@AGENTS.md

## Claude Code 固有

- クラウドのセッションには `~/.claude/CLAUDE.md`（ユーザー設定）が無い。必要な決まりは `AGENTS.md` に書く
- クラウドには Android SDK が無いことがある。ビルドと lint は CI を正とし、実行していなければ「未実行」と書く
