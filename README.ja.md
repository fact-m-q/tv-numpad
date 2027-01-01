# TV Numpad

[English](README.md) | **日本語**

安いUSBテンキーを、Google TVの再生リモコンとして使うためのアプリです。シーク、倍速の変更、OPスキップなどがキー1つでできます。TV単体で動き、root化は不要です。導入後はPCも要りません。

対応アプリ：

- **DMM TV**（`com.dmm.app.androidtv`）
- **YouTube（Android TV版）**（`com.google.android.youtube.tv`）

メディアセッションに対応した他のアプリでは、基本操作（再生/一時停止、シーク、次へ/前へ）だけが使えるはずですが、未検証です。

> 非公式のプロジェクトで、DMM、Google、エレコムとは関係ありません。各アプリの画面構成に依存しているため、アプリの更新で動かなくなることがあります。

## キー配置

| キー | DMM TV | YouTube |
|---|---|---|
| `5` | 再生 / 一時停止 | 再生 / 一時停止 |
| `4` / `6` | -10秒 / +10秒 | -10秒 / +10秒 |
| `1` / `3` | -30秒 / +30秒 | -30秒 / +30秒 |
| `2` / `8` | -90秒 / +90秒 | -90秒 / +90秒 |
| `+` / `-` | 速度を1段上げる / 下げる | 速度を1段上げる / 下げる |
| `*` / `0` / `/` | 1.0倍 / 1.5倍 / 2.0倍 | 1.0倍 / 1.5倍 / 2.0倍 |
| `Enter` | OP / EDスキップ | 再生 / 一時停止 |
| `Tab` | 次の話 | 次の動画 |
| `.` | 最初から再生 | 前の動画 |
| `7` / `9` | 音量を下げる / 上げる | 音量を下げる / 上げる |
| `Backspace` | 戻る | 戻る |

配置を変えるには、[TvNumpadAccessibilityService.java](src/com/tvnumpad/TvNumpadAccessibilityService.java) の `dispatchKeyCode()` を編集してください。

## 動作確認環境

- Google TV Streamer、Android 14（API 34）
- エレコム TK-TDM017BK（2.4GHz USBレシーバー）：[Amazon.co.jp](https://link.amazon/B03KFvwgl) **（広告・アフィリエイトリンク）**
- DMM TV 2.62.0、YouTube（Android TV版）8.03.302

> Amazonのアソシエイトとして、音質派は適格販売により収入を得ています。

Android 13（API 33）以降が必要です。YouTubeの速度変更は、1920x1080のスクリーンショットに合わせて調整しています。

## ビルド（Windows）

JDK 17と、`%LOCALAPPDATA%\Android\Sdk` に入れたAndroid SDK（`platforms;android-34` と `build-tools;34.0.0`）が必要です。Gradleは使いません。

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

APKは `build\tv-numpad.apk` にできます。初回のビルドで `debug.keystore` が作られます。インストール済みのアプリを更新するには同じ鍵が必要なので、消さずに残してください。

## インストール

TVで開発者向けオプションとデバッグ（ワイヤレスまたはUSB）を有効にしてから、次を実行します。

```
adb connect <TVのIPアドレス>:5555
adb install -r build/tv-numpad.apk
adb shell cmd notification allow_listener com.tvnumpad/com.tvnumpad.MediaNotificationListener
```

次に、ユーザー補助サービスを有効にします。この設定は1つのリストになっていて、書き込むと中身がすべて置き換わるので、**先に今の値を確認してください**。

```
adb shell settings get secure enabled_accessibility_services
```

`null` または空だった場合：

```
adb shell settings put secure enabled_accessibility_services com.tvnumpad/.TvNumpadAccessibilityService
```

他のサービスが表示された場合は、それを残して `:` でつなぎます。

```
adb shell settings put secure enabled_accessibility_services <今の値>:com.tvnumpad/.TvNumpadAccessibilityService
```

最後に：

```
adb shell settings put secure accessibility_enabled 1
```

## 権限とプライバシー

- **ユーザー補助サービス**：テンキー入力の受け取り、DMM TVのボタン操作、YouTubeの速度メニューの位置を調べるためのスクリーンショットに使います。スクリーンショットはメモリ上で処理し、保存しません。
- **通知へのアクセス**：メディアセッションを操作するために、Androidの仕様上必要です。通知の内容は読みません。
- インターネット権限は要求しません。

既知の制限：

- 一部の内蔵リモコンを除き、**テンキー以外の外付けキーボードにも反応します**。
- **それらのキーボードで押したキーは、システムログに記録されます**（`logcat`、タグは `TvNumpad`）。サービスが有効な間は、外付けキーボードでパスワードを入力しないでください。
- 下記のデバッグ用ブロードキャストには権限チェックがなく、TVに入っている他のアプリからも再生操作の命令を送れます。

## デバッグ

```
adb logcat -s TvNumpad
adb shell am broadcast -a com.tvnumpad.STATUS
adb shell am broadcast -a com.tvnumpad.ACTION --es cmd seek_fwd --ei sec 30
adb shell am broadcast -a com.tvnumpad.ACTION --es cmd speed_set --ef value 1.5
```

## 仕組み

- **シークと再生/一時停止**：アプリの `MediaSession` を使います。
- **DMM TVの速度変更、スキップ、次の話**：画面上のボタンをビューIDで探して押します。
- **YouTubeの速度変更**：APIがなく、画面の要素も読み取れません。そのため十字キー操作で設定メニューを開き、どのメニューのどの行にいるかをスクリーンショットで確かめながら操作します。

## ライセンス

[MIT](LICENSE)
