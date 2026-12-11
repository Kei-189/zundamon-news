# ずんだもんの朝ニュース

毎朝 6:15 に GitHub Actions が自動で動き、7:00 ごろまでに Podcast を 1 本配信します。
エピソードは約 6〜7 分で、経済・海外・国内のニュースと、推しアイドルの最新情報をずんだもんが読み上げます。

```
ニュース収集（Google ニュース / Yahoo!ニュースの RSS）
  → Claude Code が原稿を書く（Claude の有料プランの利用枠を使う。API の追加料金なし）
  → VOICEVOX（ずんだもん）で読み上げて MP3 にする
  → GitHub Pages に Podcast フィードとして公開する
```

## 初回セットアップ（15 分くらい）

### 1. GitHub にリポジトリを作る
1. https://github.com にログインする。アカウントがなければ無料で作成する。
2. 右上の「＋」→「New repository」を押す。
   - Repository name: `zundamon-news`（好きな名前でよい）
   - **Public** を選ぶ。無料で GitHub Pages を使うには Public が必要。
   - 「Create repository」を押す。
3. 作ったリポジトリの画面で「uploading an existing file」を押す。このフォルダの中身（`.github` フォルダも含めて全部）をドラッグ＆ドロップし、「Commit changes」を押す。
   - `.github` フォルダがアップロードされない場合は、「Add file」→「Create new file」でファイル名に `.github/workflows/daily.yml` と入力し、中身を貼り付けて保存する。

### 2. Claude のトークンを登録する
1. PC の PowerShell で Claude Code をインストールする。
   ```powershell
   irm https://claude.ai/install.ps1 | iex
   ```
2. トークンを発行する。ブラウザでログインすると、`sk-ant-oat...` で始まるトークンが表示される。
   ```powershell
   claude setup-token
   ```
3. GitHub のリポジトリで「Settings」→「Secrets and variables」→「Actions」→「New repository secret」を開く。
   - Name: `CLAUDE_CODE_OAUTH_TOKEN`
   - Secret: さっきのトークン
   - 「Add secret」を押す。

> トークンはパスワードと同じ扱いです。人に見せたり、ファイルに書いてアップロードしたりしないでください。

### 3. 1 回目を手動で実行する
1. リポジトリの「Actions」タブを開く。初回は「I understand my workflows, go ahead and enable them」を押す。
2. 左の「朝のニュース配信」→ 右の「Run workflow」→「Run workflow」を押す。
3. 10 分ほどで緑のチェックがつく。赤くなったら、そのログを Claude に見せて相談する。

### 4. GitHub Pages を有効にする（1 回目の実行が成功した後）
1. 「Settings」→「Pages」を開く。
2. 「Build and deployment」の Source で「Deploy from a branch」を選び、Branch を `gh-pages` / `/ (root)` にして「Save」を押す。
3. 1〜2 分待ってから `https://<GitHubのユーザー名>.github.io/zundamon-news/` を開くと、再生ページが表示される。

### 5. スマホで購読する
フィード URL: `https://<GitHubのユーザー名>.github.io/zundamon-news/feed.xml`

- **iPhone（Apple Podcasts）**: 「ライブラリ」→ 右上の「…」→「URL で番組をフォロー」に貼り付ける。
- **Android**: Pocket Casts や AntennaPod などのアプリで「URL で追加」を選び、フィード URL を貼り付ける。
- アプリの設定で、新しいエピソードの自動ダウンロードをオンにしておく。これで毎朝アプリを開いて再生ボタンを押すだけになる。

## カスタマイズ（`config.json`）
| 項目 | 内容 |
|---|---|
| `voice.speed_scale` | 読み上げの速さ（1.0 が標準、今は 1.1） |
| `voice.speaker_id` | VOICEVOX の話者。3 = ずんだもん（ノーマル）、1 = あまあま、7 = ツンツン |
| `script.target_chars` | 原稿の文字数。約 330 文字で 1 分 |
| `script.say_when_no_idol_news` | `true` にすると、情報がなかった人のことも一言伝える |
| `sections` | ニュースのジャンルと RSS |
| `idols.members` | アイドルの追加・削除。`keywords` は見出しに含まれるべき名前 |
| `show.keep_days` | 何日分のエピソードを残すか |

原稿の口調や選び方は `prompts/write_script.md` で変えられます。
起動時刻は `.github/workflows/daily.yml` の `cron` で設定します。時刻は UTC なので、日本時間から 9 時間引いた値を書きます。

## 専用 Android アプリ（`android/`）
フィードを読んで再生するだけのシンプルなアプリです。
- 最新回を大きな再生ボタンで再生。続きから再生、速度変更（1.0〜2.0倍）、15秒戻る／30秒進む、ロック画面・イヤホン操作
- 裏で動くのは朝だけ。6:30 に確認し、まだなら 8:30 まで 10 分おきに再確認。見つかったら端末に保存して「今日のニュースが届いたのだ！」と通知（タップですぐ再生）し、翌朝まで眠る
- 画面の下に現在時刻と、豊橋市の今日の天気・昨日との気温差（Open-Meteo、アプリを開いたときだけ取得）
- 裏での確認を止められないよう、アプリの案内に従って「電池の最適化」をオフにしてください

ビルド: JDK 17 と Android SDK（platform 34）を入れて、`android` フォルダで `gradlew assembleDebug`。
できた `app/build/outputs/apk/debug/app-debug.apk` をスマホに入れます。
通知のテスト: タイトル「ずんだもんニュース」を長押しして、ホームに戻ると 20 秒後に通知が出ます。

## 注意
- 音声は VOICEVOX:ずんだもん を使っています。利用規約により、クレジット表記（フィードと再生ページに記載済み）が必要です。
- リポジトリと Podcast は公開状態です。URL を知っている人は聞けます。`itunes:block` を付けているので、Podcast の検索には載りません。
- 原稿づくりは Claude の有料プランの利用枠を少し使います。1 日 1 回、数分程度です。
- 定期実行が 60 日で止まらないように、毎回ワークフローを再有効化しています。
