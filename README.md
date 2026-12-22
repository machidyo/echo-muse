# echo-muse

Amazon Echo Show 5（第2世代 / `C76N8S` / コードネーム `cronos`、LineageOS 18.1）上で Meta の [muse-gadget-sdk](https://github.com/facebookincubator/muse-gadget-sdk) プロトコルおよび「Hey Muse」ウェイクワードエンジンをネイティブ動作させ、Alexa のようにハンズフリー音声対話とリアルタイム字幕・公式アバター表示を行う Android スマートディスプレイ実装です。

## このフォークについて

本リポジトリーは、[nuits_jp](https://github.com/nuitsjp) 氏による [echo-muse](https://github.com/nuitsjp/echo-muse) のフォークです。原プロジェクトの実装はそのままに、以下の環境と機能を追加しています。

- **Echo Show 5 第1世代（`H23K37` / コードネーム `checkers`、LineageOS 18.1）での動作を確認**しています。第1世代では入力デバイス名が `gating` になるため、マイクミュートボタン用のキーレイアウトは `gating.kl`（`key 116 WAKEUP`）として配置します（`scripts/gpio-privacy-button.kl` と同趣旨）。
- **縦画面の Android スマートフォン**でも待受音声端末として使えるよう、縦積みカード型のレイアウトを追加しました。スマートフォン側の動作確認は **OPPO Reno5 A**（縦画面表示）でのみ行っており、他の機種では未確認です。
- 待受画面への**天気・注意報警報ボード**と **ICS カレンダーの予定表示**、ブラウザーから設定できる **Web 設定ページ**などを追加しています（詳細は「フォークでの追加・変更点」）。

## スクリーンショット

Echo Show 5（横画面）の待受・設定・Web 設定ページと、スマートフォン（縦画面）の各画面です。地域名や予定のタイトルなどはマスクしています。

**Echo 待受**

<img src="images/echo_standby.png" alt="Echo 待受" width="640">

**Echo 設定**

<img src="images/echo_settings.png" alt="Echo 設定" width="640">

**Echo Web 設定**

<img src="images/echo_websetup.png" alt="Echo Web 設定" width="640">

| スマホ待受 | スマホ設定 | スマホ Web 設定 |
| --- | --- | --- |
| <img src="images/oppo_standby.png" alt="スマホ待受" width="230"> | <img src="images/oppo_settings.png" alt="スマホ設定" width="230"> | <img src="images/oppo_websetup.png" alt="スマホ Web 設定" width="200"> |

## フォークでの追加・変更点

### 待受情報ボード（天気・注意報警報）

- 気象庁の予報データ（府県予報）と注意報・警報フィード（r8 形式）を表示します。対象地域は設定画面で**都道府県 → 予報エリア → 市町村**の3段階で選択します。
- 地域が**未選択の間はボード全体を表示しません**（既定値としての地域名や座標はコードに含まれていません。座標は選択した市町村からジオコーディングで取得します）。
- 「これから2時間」の降水見通し（Open-Meteo）と7日間の週間予報を併せて表示し、注意報・警報があるときは画面下部に帯を表示します（帯の表示に合わせて各パネルが重ならないよう自動でずらします）。
- データの取得に失敗した場合は古い情報を出し続けず、最終取得から3時間を超えた要素から順に非表示にします。注意報・警報の判定は発表プロダクト単位で行い、取得結果が2回連続で一致したときに表示へ反映します。

### 予定カレンダー（ICS）

- iCalendar（ICS）フィードの URL を登録すると、待受画面に今日・明日の予定を表示します。**複数の ICS を登録でき**、まとめて表示します。
- 表示は **[今日] [明日] タブ**切り替えで、時間指定の予定は**開始–終了時刻**付き、終日の予定は背景色で強調します。終了した予定は表示から外れ、件数が多い場合は自動スクロールします。
- 状態に応じて表示を切り替えます：未設定のときは枠ごと非表示、取得に失敗したときは「取得失敗」、取得できたが予定がないときは「今日の予定無し」と表示します。
- 登録は最大10件・1件あたり2,048文字・全体8,000文字まで（入力欄に残り文字数を表示）。取得時は https のみ・認証情報埋め込み不可・名前解決した IP が公開アドレスの場合のみ取得・リダイレクト先の再検証・サイズ上限などの検証を行います。

> [!CAUTION]
> **ICS のアドレスは秘密情報です。** ICS の URL は、それを知っている人がカレンダーの内容を読み取れる、いわばパスワードと同じものです。公開リポジトリーへのコミットや、スクリーンショットへの写り込みに注意してください。本アプリでは ICS アドレスは端末内の設定にのみ保存され、コードには含まれません。

### Web 設定ページ

- 設定画面の「カレンダー」行にある **[Webから設定]** を押したときだけ、端末が一時的な Web サーバー（固定ポート `18080`）を起動し、同じ LAN のブラウザーから ICS アドレスなどをコピー＆ペーストで入力できます。長い URL を端末の画面で打ち込む必要がありません。
- 端末の画面には **6桁の PIN・QR コード（URL のみを含む）・アクセス用 URL・残り時間**を表示します。セッションは**5分で自動終了**し、保存が完了しても終了します。
- 不正対策として、PIN の試行は5回まで、フォームにはワンタイムの CSRF トークン（保存ごとに更新）を使い、接続は LAN のプライベートアドレスからのみ受け付けます。認証が済むまでは登録済みの ICS アドレスを一切返しません。保存時には上記の ICS 検証をそのまま適用します。

### 縦画面（スマートフォン）レイアウト

- 動作確認は **OPPO Reno5 A** の縦画面表示でのみ行っています。他のスマートフォン機種では未確認です。
- 縦長画面では、時計とアバターのヒーローカード、天気カード、週間予報カード、予定カードを縦に積むウィジェット型レイアウトになります（横画面のレイアウトは従来どおり）。
- アプリが背面に回るとウェイクワード検知を止めます（手で操作している間や ADB 操作の邪魔をしません）。ADB ブロードキャストによる検知の一時停止／再開にも対応します。
- 給電中なのに電池残量が減っていく場合は画面の輝度上限を抑える充電優先制御を行います（プラグ側の充放電サイクル制御とは役割分担します）。

### 通話と操作まわり

- **セッション上限を設定化**：音声通話の上限を5分／10分／15分／30分／60分から選べるようにし、通話画面に残り時間のカウントダウンを表示します。
- **ソフトウェアミュート**：待受画面のマイク表示をタップしてミュートできます（ハードウェアのミュート機構が働かない ROM 向け）。
- ウェイクワードの**感度設定を永続化**し、再起動後も復元します。
- **常時全面（キオスク）**：HOME 候補化と画面固定（Lock Task）で待受を常時前面に保ちます。設定で ON／OFF できます。
- 通話用 wake lock は時間制限なしで保持し、通話終了時に解放します。
- 設定で ON／OFF できる**診断ログ**を追加しました。

### 設定画面

- 「予定カレンダー」行を「カレンダー」に改め、**[設定] と [Webから設定] を同じ行**にまとめました。
- 「Hey Muse で呼び出す」と感度（低／標準／高）を1行に統合しました。呼び出すが OFF のときは感度チップがグレーアウトして変更できません。
- 行間を広げ、タイトルと先頭行が重ならないよう余白を調整しました。縦画面では幅の広い行（呼び出す＋感度、Bluetooth ペアリング、セッション上限）を区切り線なしの2段グループに分割し、ラベルが切れないようにしています。

## 構成

| パス | 役割 |
| --- | --- |
| `native/wakeword/muse_wakeword_jni.c` | `muse-gadget-sdk` の ExecuTorch + ESP-NN + TFLite Microfrontend 製「Hey Muse」推論器（`hey_muse.pte` 内蔵）と 24kHz→16kHz リサンプラーを Android から呼び出す JNI ブリッジ |
| `scripts/build_wakeword.py` | SHA-256 検証済みの ESP Component Registry アーカイブを取得し、Android NDK で `armeabi-v7a` 向け `libmuse_wakeword.so` をビルドするスクリプト |
| `native/opus/muse_opus_jni.c` / `scripts/build_opus.py` | Xiph 公式 `libopus 1.5.2`（SHA-256 検証済み）を Android NDK で `armeabi-v7a` 向け `libmuse_opus.so` としてビルドし、48kHz モノラル 20ms の Opus エンコード／デコードを提供する JNI ブリッジ |
| `app/src/main/java/jp/nuits/echomuse/protocol/` | BLE Community Pairing v5（`p256-hkdf-sha256-aes-gcm-v1`）、`Noise_XX_25519_AESGCM_SHA256` 多重化トランスポート、Muse Device API（VM 選択・起床・3時間ごとのトークンローテーション）、24kHz PCM16LE リアルタイム音声通話、公式アバター同期（`AvatarSync`：`/api/gadget/identity` からの静止画・状態別 MP4 動画取得・キャッシュ） |
| `app/src/main/java/jp/nuits/echomuse/rtc/` | リアルタイム動画通話（Thrift Compact JOIN、自己署名 P-256 DTLS ID、ICE-lite STUN UDP/TCP レース、RFC 3711 SRTP/SRTCP、RTP H.264 FU-A/STAP-A 再構成、Opus 双方向音声） |
| `app/src/main/java/jp/nuits/echomuse/video/` | MediaTek ハードウェア H.264 デコーダー（`MediaCodec` / `OMX.MTK.VIDEO.DECODER.AVC`）を `TextureView` `Surface` へゼロコピー描画するデコーダー |
| `app/src/main/java/jp/nuits/echomuse/ble/` | Android `BluetoothLeAdvertiser` / `BluetoothGattServer` による `MuseGadgetXXXXXX` BLE ペアリング周辺機器実装 |
| `app/src/main/java/jp/nuits/echomuse/audio/` | 24kHz モノラル `AudioRecord` / `AudioTrack` 入出力、24kHz PCM 合成チャイム（検知・接続完了・終了）、本体上部マイク遮断ボタン検知 |
| `app/src/main/java/jp/nuits/echomuse/service/` | 常駐 ForegroundService（`EchoMuseService`）と ADB 制御用 `AdminCommandReceiver`（`android.permission.DUMP` 保護） |
| `app/src/main/java/jp/nuits/echomuse/ui/` | Echo Show 5 の 960×480 横長タッチ画面向け UI（四辺外周シグナルフレーム＋左右2カラム構成、焼き付き防止モーション、夜間減光モード） |
| `app/src/main/java/jp/nuits/echomuse/board/` | 待受情報ボードと予定カレンダーのデータ取得（気象庁の予報・注意報警報フィード、ICS フィードの解析と検証）【フォークで追加】 |
| `app/src/main/java/jp/nuits/echomuse/web/` | Web 設定ページ（一時的な LAN 向け Web サーバーと QR コード生成）【フォークで追加】 |
| `scripts/set-sdk-token.ps1` | PC から ADB 経由で SDK トークン（`mgst_...`）の登録と BLE ペアリング受付開始を行う補助スクリプト |
| `scripts/gpio-privacy-button.kl` | 本体上部マイクミュートボタン（`gpio-privacy-button` / `key 116`）が `Generic.kl` で `POWER`（画面消灯・ロック）に割り当てられるのを防ぎ、`WAKEUP` に分離するためのキーレイアウト定義（`/system/usr/keylayout/gpio-privacy-button.kl`） |

## ビルドとテスト

`armeabi-v7a` 向けのネイティブライブラリと公式プロトコル適合テストベクターはリポジトリーに同梱されているため、クローン直後に単体テストと APK ビルドを実行できます。

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

ネイティブライブラリ（`libmuse_wakeword.so` / `libmuse_opus.so`）をソースから再ビルドする場合は、Android NDK を導入したうえで `muse-gadget-sdk` を `.cache/muse-gadget-sdk` に取得してビルドスクリプトを実行します（`ANDROID_NDK_HOME` / `ANDROID_SDK_ROOT` または標準の Android SDK パスを自動検出します）。

```powershell
mise run verify-interop
python scripts/build_wakeword.py
python scripts/build_opus.py
```

## 初回セットアップ（Muse アプリとのペアリング）

1. [gadgets.muse.ai/settings/sdk-tokens](https://gadgets.muse.ai/settings/sdk-tokens) で SDK トークン（`mgst_...`、48文字）を発行します。
2. Echo Show 5 を USB（または同一 LAN のワイヤレス ADB）で接続し、以下を実行してトークン登録と BLE ペアリング受付（10分間）を開始します（本体画面から直接入力することも可能です）。

```powershell
pwsh scripts/set-sdk-token.ps1 mgst_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx -OpenPairing
```

3. スマートフォンの **Muse** アプリを開き、**Settings > Devices > Developer mode** で **Allow community devices** を有効にします。
4. **Settings > Devices > ＋ (Add Device)** から、Echo Show 5 の画面に表示されている **`MuseGadgetXXXXXX`** を選択し、案内される現在の Wi-Fi 接続を選んで完了します。

ペアリング完了後は待機時計画面に移行し、**「Hey Muse」** と話しかけるか画面の **「タップして話す」** を押すだけでリアルタイム音声対話が始まります。

## 電波法・運用上の注意

- LineageOS 導入時に `/system/vendor/build.prop` へ `ro.boot.wificountrycode=JP` を設定し、`Wifi Country Code = JP` で動作させています。
- 5GHz 帯の屋外・親機制限を避けるため、端末の Wi-Fi テザリング（SoftAP）機能は使用しないでください。

## ライセンス

本リポジトリーのコードは [MIT License](LICENSE) の下で公開されています。同梱のネイティブライブラリおよびプロトコル適合テストベクターに含まれるサードパーティ製オープンソースソフトウェアの著作権表示・ライセンス条件については [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) を参照してください。
