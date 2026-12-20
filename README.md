# EastDynmapBridge

Dynmap を入れた Paper サーバー用のプラグインです。Velocity の [LunaChatWebhook](https://github.com/a-server-dev/LunaChatWebhook) と組み合わせて、次のことをします。

- LunaChat の全体チャットを、どのサーバーの発言でも Dynmap の Web チャットに出す
- ほかのサーバーにいる人を、Dynmap のプレイヤー一覧に「名前 (サーバー名)」で出す
- Dynmap の Web チャットの発言を、全サーバーに流す（Velocity が取りに来る）

## 必要なもの

- Paper 26.3
- Dynmap 3.9
- Java 25

## ビルド

```
./gradlew build
```

`build/libs/EastDynmapBridge.jar` ができます。

## 設定（plugins/EastDynmapBridge/config.yml）

| キー | 内容 |
|---|---|
| `bind` / `port` | LunaChatWebhook からの通信を待ち受ける場所。既定は `127.0.0.1:8592` |
| `token` | LunaChatWebhook の `token` と同じ値。空なら確かめない |
| `dynmap-web-dir` | Dynmap の web フォルダー。空なら `plugins/dynmap/web` |
| `webchat-to-global` | Web チャットの発言を全サーバーに流すか |

待ち受ける場所は次の 3 つです。

- `/chat` … 発言を受けて、全体チャンネルで止められていないものだけを Dynmap に出す
- `/players` … プレイヤー一覧を受ける
- `/webchat` … ためておいた Web チャットの発言を返す（30 秒より古いものは捨てる）

## プレイヤー一覧を出すための Dynmap の設定

`plugins/dynmap/configuration.txt` の `components:` に、次を足してください。

```yaml
  - class: org.dynmap.ClientComponent
    type: remoteplayers
```

プラグインは起動のたびに `web/js/remoteplayers.js` を置き直し、一覧を `web/eastdynmapbridge/remoteplayers.json` に書きます。
LunaChatWebhook から一覧が届かなくなったときや、このサーバーや Velocity が止まったときは、一覧を空にします。
