# DomNametag 0.1.0

運営がプレイヤーの頭上の名前を非表示・再表示するプラグインです。hub / Main / Sigen が共有 MySQL の同じテーブルを読み、非表示状態を同期します。再ログインやサーバー再起動後も状態を維持します。

## 前提

- Paper / Purpur 1.21.8、Java 21。
- proxy に **Velocitab 1.7.11-dc1**、hub / Main / Sigen の3台それぞれに **EconomyCore 1.0.2** が必要です。
- MySQL とサーバー提供の MySQL JDBC ドライバが必要です。外部ライブラリは同梱しません。
- メインスコアボードを使用します。`dnt.` で始まる team 名は本プラグイン専用として予約してください。

## 使い方

権限は `domnametag.admin`（既定: op）です。コンソールからも操作できます。

| コマンド | 動作 |
| --- | --- |
| `/nametag hide <名前>` | オンライン、またはそのサーバーのキャッシュに存在する人を非表示にする |
| `/nametag show <名前>` | 非表示を解除する。保存名でも指定できる |
| `/nametag list` | このサーバーが保持している非表示一覧を表示する |
| `/nametag reload` | 設定を再読込し、DB 接続を張り直して直ちに読み込む |

hide / show は DB 書き込みが成功してから操作元のスコアボードに反映します。他のサーバーには次回の poll で伝わります（既定5秒）。ログイン時や DB 読み込み後も整合させます。名前変更後のログインでは保存名を更新します。

## 設定

初回起動時に `plugins/DomNametag/config.yml` を生成します。**配置時に CookingPlugin の資格情報を `database.username` / `database.password` に書き写してください。** 同梱値は `CHANGE_ME` です。3台の接続先とテーブルを揃えてください。

| キー | 既定値・意味 |
| --- | --- |
| `database.host` / `database.port` | `localhost` / `3306` |
| `database.database` / `database.table` | `minecraft` / `domnametag_hidden` |
| `database.username` / `database.password` | `CHANGE_ME` / `CHANGE_ME` |
| `database.useSSL` | `false` |
| `database.allowPublicKeyRetrieval` | `true` |
| `database.characterEncoding` | **`UTF-8`**。JDBC には `utf8mb4` を指定しない |
| `database.serverTimezone` | `Asia/Tokyo` |
| `database.connect-timeout-ms` | `5000` |
| `database.socket-timeout-ms` | `15000` |
| `sync.poll-seconds` | `5` 秒（1未満は1として扱う） |
| `sync.reconcile-ticks` | `40` tick（1未満は1として扱う） |

テーブル名は `[A-Za-z0-9_]{1,64}` のみ有効です。不正な値は警告し、既定名を使用します。テーブルは自動作成するため、DB ユーザーに CREATE / SELECT / INSERT / UPDATE / DELETE 権限が必要です。保存列は `uuid`、`name`、`hidden_by`、`updated_at` です。

DB 操作は Bukkit の非同期ワーカーで順番に実行し、結果はメインスレッドで反映します。DB 障害中も直前のキャッシュで動作し、書き込みの失敗をコマンド実行者に通知します。警告は障害開始時に1回、復旧通知は復旧時に1回です。起動時に DB を読めなくても無効化せず、空のキャッシュで再試行します。reload 時の失敗では、それまでのキャッシュを保持します。

## team の扱い

元 team `T` から `dnt.T` に移し、表示名・prefix・suffix・色・友軍設定・各 Option を差分同期します。`NAME_TAG_VISIBILITY` は常に `NEVER` です。元 team がない人には `dnt.hidden` を使用します。解除時には写しの名前から元 team を探して戻し、元 team が消えていれば写しから外します。空の写しは削除します。

ほかのプラグインや `/team join` によって所属が変わった場合も、次の整合処理で新しい所属から写しを作ります。終了時は team を復元せず、`scoreboard.dat` に残します。メインスコアボード以外の独自スコアボードを各プレイヤーに割り当てる構成は対象外です。

## ビルド・配置手順

1. このディレクトリで `bash build.sh` を実行します。Java 21 とサーバー API が必要です。必要なら `LIBS` または `SERVER_LIBS` を指定します。
2. 生成物は `dist/DomNametag-0.1.0.jar` です。
3. 本番への配置と停止・再起動は、それぞれ許可を得た作業として実施してください。既存データがあれば JAR・設定・DB・`scoreboard.dat` をバックアップします。
4. 許可された停止期間中に hub / Main / Sigen の `plugins/` に JAR を配置し、各 `plugins/DomNametag/config.yml` に同じ DB 設定を用意します。
5. 許可された起動・再起動後、DB 読み込みに問題がないことを確認します。hide / show が3台に伝わること、元 team の prefix と色が維持されること、再ログイン・再起動後も非表示が維持されることを実機で確認します。

この成果物の作成では、配置・本番操作・実機確認は実施していません。
