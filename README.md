# Pixel Canvas

[![CI](https://github.com/quandd161/pixel-canvas/actions/workflows/ci.yml/badge.svg)](https://github.com/quandd161/pixel-canvas/actions/workflows/ci.yml)

Một bức tranh 1000 x 1000 ô mà mọi người cùng vẽ và thấy nhau ngay lập tức. Mỗi người tô một ô sau mỗi 5 giây.

Hiện tại: đã xong cả 15 giai đoạn. Kết quả từng bước nằm ở cuối file.

## Chạy

Cần Java 25 và Docker.

```bash
docker compose up -d --wait     # Redis ở cổng 6380, Kafka ở cổng 29092
./mvnw spring-boot:run          # http://localhost:8080
./mvnw test                     # dùng Redis và Kafka riêng qua Testcontainers
```

Mở hai cửa sổ (một cửa sổ ẩn danh) để thấy realtime.

Chạy cụm hai node sau load balancer, ở http://localhost:8090:

```bash
./mvnw package
docker compose --profile cluster up -d --build --wait
docker compose --profile cluster rm -sf app nginx       # tắt cụm, giữ Redis và Kafka
```

Chạy cụm có dự phòng: 2 nginx, 3 Kafka, 2 Redis, 3 Sentinel, 2 node, ở http://172.30.77.10. Địa chỉ này do hai nginx dùng chung và chỉ mở được trên Linux. Trên macOS và Windows hãy dùng http://localhost:8090, nhưng cổng này luôn dẫn tới nginx thứ nhất nên không có dự phòng cho nginx. Cụm này có bức tranh riêng và cần khoảng 2 GB RAM:

```bash
./mvnw package
docker compose -f compose.yml -f compose.ha.yml --profile cluster up -d --build --wait
docker compose -f compose.yml -f compose.ha.yml --profile cluster down      # thêm -v để xóa cả bức tranh
```

### Ba máy

Cụm ở trên chạy trên một máy, nên máy đó hỏng là mất hết. `compose.machine.yml` chia cụm ra ba máy, mất máy nào cũng chạy tiếp. Thử trên một máy Linux, với ba máy giả lập (mỗi máy là một container có Docker riêng), cần khoảng 5 GB RAM và 10 GB đĩa trống:

```bash
./mvnw package
loadtest/machines.sh up             # http://172.30.78.10
loadtest/machines.sh kill 1         # máy 1 mất điện; "start 1" bật lại
loadtest/machines.sh cut 1          # máy 1 đứt mạng; "join 1" nối lại
loadtest/machines.sh down           # xóa hết
DOMAIN=canvas.test loadtest/machines.sh up      # với HTTPS và chứng chỉ thử; loadtest/https.sh kiểm tra
```

Với ba máy Linux thật trong cùng một mạng LAN: chép thư mục này (đã `./mvnw package`) lên cả ba, tạo file `.env` trên từng máy, rồi chạy `docker compose up -d --build` trên từng máy. Lần đầu tiên, trang chỉ mở được khi cả ba máy đã chạy, có thể chậm thêm khoảng một phút. Về sau hai máy là đủ.

```bash
COMPOSE_FILE=compose.yml:compose.machine.yml
COMPOSE_PROFILES=cluster,monitoring
MACHINE=1                   # 1, 2 hoặc 3: khác nhau trên từng máy
ADDRESS=10.0.0.1            # địa chỉ của chính máy này, cũng khác nhau
INTERFACE=eth0              # card mạng có địa chỉ đó
MACHINE_1=10.0.0.1          # từ đây trở xuống giống nhau trên cả ba máy
MACHINE_2=10.0.0.2
MACHINE_3=10.0.0.3
SHARED_ADDRESS=10.0.0.10/24 # một địa chỉ còn trống trong mạng; người dùng mở địa chỉ này
```

Trước khi mở cho người ngoài:

- **Tường lửa là bắt buộc.** Kafka, Redis và Sentinel không có mật khẩu, nên ai vào được các cổng đó là sửa được bức tranh. Người ngoài chỉ được vào cổng 80 và 443. Giữa ba máy cần mở các cổng 6379, 8080, 8081, 9092, 9094 (cả UDP), 9193, 26379 và giao thức VRRP (số 112). Riêng cổng 9094 do Docker mở nên `ufw` không chặn được, hãy chặn ở tường lửa của mạng.
- **Đồng bộ giờ cả ba máy** (NTP): độ trễ, lịch sử và giấy phép CAPTCHA đều dùng giờ của máy.
- **Nhiều nhà cung cấp cloud không cho hai máy dùng chung một địa chỉ.** Khi đó hãy dùng load balancer của họ trỏ tới cổng 80 và 443 của cả ba máy, ở chế độ TCP để HTTPS đi thẳng tới nginx.

Theo dõi cụm: thêm `--profile monitoring` vào lệnh `up` của một trong hai cụm, rồi mở http://localhost:3001 (Grafana, không cần đăng nhập). Prometheus ở http://localhost:9091. Cảnh báo được gửi qua email, mặc định vào hộp thư thử ở http://localhost:8025. Phần này cần thêm khoảng 450 MB RAM.

```bash
docker compose --profile cluster --profile monitoring up -d --build --wait
docker compose --profile monitoring rm -sf prometheus grafana redis-exporter alertmanager mailpit      # tắt phần theo dõi của cụm thường
```

Với cụm có dự phòng, thêm `--profile monitoring` vào cả lệnh `down`.

Để nhận cảnh báo ở địa chỉ thật, tạo file `.env` (đã nằm trong `.gitignore`) rồi chạy lại lệnh `up`:

```bash
ALERT_EMAIL_TO=ban@example.com
ALERT_EMAIL_FROM=canvas@example.com
ALERT_SMTP_HOST=smtp.example.com:587
ALERT_SMTP_TLS=true
ALERT_SMTP_USER=canvas@example.com
ALERT_SMTP_PASSWORD='...'           # giữ dấu nháy đơn; mật khẩu không được chứa dấu nháy đơn
```

Để dùng HTTPS với tên miền của bạn (mặc định tắt), thêm vào `.env`:

```bash
DOMAIN=canvas.example.com
HTTP_PORT=80        # mở cho bên ngoài; cụm ba máy không cần hai dòng này
HTTPS_PORT=443
```

Tên miền phải trỏ tới cụm, và cổng 80 với 443 phải mở từ Internet. Cụm tự xin chứng chỉ của Let's Encrypt trong khoảng một phút, rồi chuyển mọi người sang HTTPS và tự gia hạn. Trong lúc chưa có chứng chỉ, trang vẫn chạy bằng HTTP. Nếu không thấy HTTPS, xem lý do bằng `docker compose logs certificate`. Muốn thử nhiều lần thì thêm `ACME_SERVER=letsencrypt-staging`, vì Let's Encrypt giới hạn số lần xin; trình duyệt sẽ không tin chứng chỉ thử đó.

Để tắt HTTPS: bỏ `DOMAIN` khỏi `.env`, chạy lại `docker compose up -d --remove-orphans`, rồi xóa chứng chỉ bằng `docker compose run --rm --entrypoint rm certificate /certs/site.pem /certs/metrics`. Trình duyệt nào từng mở trang vẫn đòi HTTPS thêm tối đa 30 ngày.

Để chặn bot bằng CAPTCHA (mặc định tắt), tạo một widget Turnstile miễn phí trong trang quản trị của Cloudflare, khai báo tên miền của trang, rồi thêm hai khóa vào `.env`:

```bash
CAPTCHA_SITE_KEY=...
CAPTCHA_SECRET_KEY=...
```

Để thử mà không cần tài khoản, dùng khóa thử của Cloudflare, luôn cho qua: `1x00000000000000000000AA` và `1x0000000000000000000000000000000AA`. Đừng dùng khóa thử trên trang thật.

## Kiến trúc

Bản giải thích từng bước, có hình: [docs/kien-truc.md](docs/kien-truc.md). Phần dưới là bản tóm tắt.

```
                          ┌─> node 1 ─┐  1. cooldown ──> Redis
Trình duyệt ──> nginx ────┤           ├
                          └─> node 2 ─┘  2. ghi ô ─────> Kafka (nguồn sự thật)
                                 ^                          │
                                 └── 3. mỗi node đọc tất cả ┘
```

- **Log trong Kafka là canvas.** Một ô được coi là đã tô khi nằm trong log, và thứ tự trong log quyết định ô nào mới hơn. Mọi thứ khác đều dựng lại được từ log. Topic có một partition (để có một thứ tự duy nhất) và được giữ mãi mãi.
- **Mỗi node giữ canvas trong RAM** (4 bit mỗi ô, 500 KB) bằng cách đọc log, và phục vụ snapshot từ đó. Không dùng consumer group, vì group sẽ *chia* ô cho các node.
- **Redis** giữ cooldown, giới hạn theo IP và một checkpoint (canvas, số đếm của heatmap và vị trí trong log), lưu mỗi 5 giây nếu canvas thay đổi. Checkpoint chỉ giúp node khởi động nhanh, mất cũng không sao.
- **Node chỉ nhận client khi đã đọc hết log**, nên không bao giờ phục vụ canvas cũ.
- **Không hụt ô khi mới vào:** server đăng ký client rồi mới gửi `hello`, client nhận `hello` rồi mới tải snapshot. Update đến trong lúc tải được giữ lại và áp dụng sau.
- **Snapshot được cache 1 giây:** khi nhiều người vào cùng lúc, chỉ khoảng một request mỗi giây tới app. Snapshot cũ có thể thiếu những ô mới nhất, nên ngay sau `hello` node gửi lại các ô của 10 giây gần nhất (`canvas.replay`).
- **Frame binary, 3 byte mỗi ô** (big-endian): 20 bit vị trí (`y * width + x`), 4 bit màu. Vì vậy canvas tối đa 1.048.576 ô. Các message điều khiển (`hello`, `rejected`, lệnh tô) vẫn là JSON cho dễ đọc.
- **Không sai màu khi hai người tô cùng một ô:** mọi node đọc cùng một log theo cùng thứ tự, và WebSocket giữ đúng thứ tự frame, nên client chỉ cần áp dụng lần lượt.
- **Tua lại lịch sử:** log được phục vụ theo từng khúc 100.000 ô ở `/api/history/{id}/{khúc}`. Khúc đã đầy không bao giờ đổi, nên được cache vĩnh viễn và chỉ đọc từ Kafka một lần. `id` gồm ID của topic, để cache không trả nhầm lịch sử của một canvas khác. Trình duyệt tải các khúc rồi tự phát lại.
- **Heatmap:** mỗi node đếm số lần tô của từng khối 10 x 10 ô ngay khi đọc log, nên `/api/heatmap` chỉ trả về 10.000 số có sẵn trong RAM. Đọc lại một ô của log hai lần không làm sai canvas, nhưng làm sai số đếm. Vì vậy số đếm và vị trí trong log được lưu cùng một lúc, và ô nào đã đếm thì bỏ qua.
- **Chống bot bằng bốn lớp,** lớp rẻ nhất chặn trước. Cấu hình ở `canvas.limits` và `canvas.captcha`:
  1. Mỗi kết nối: gửi quá 20 message liền một lúc, hoặc quá 5 message/giây kéo dài, thì bị ngắt. Tính trong RAM, không gọi Redis.
  2. Mỗi địa chỉ IP: tối đa 50 kết nối tới một node.
  3. CAPTCHA (nếu bật): xem thì tự do, tô ô đầu tiên thì phải giải. Giải xong được một giấy phép có chữ ký, dùng trong 1 giờ và gắn với một `uid`. Node nào cũng tự kiểm tra được giấy phép, không cần Redis hay Cloudflare.
  4. Mỗi địa chỉ IP trên toàn cụm: 20 ô liền một lúc, rồi 2 ô/giây. Thuật toán GCRA chạy trong Redis, cùng một bước atomic với cooldown. IPv6 tính theo khối /64.
- **Dự phòng** (`compose.ha.yml`), mỗi loại dữ liệu một mức an toàn:
  - *Kafka* giữ bức tranh nên không được mất ô nào. Mỗi ô có 3 bản, và chỉ được tính là đã tô khi ít nhất 2 broker đã có nó.
  - *Redis* chỉ giữ cooldown và checkpoint nên chép sang bản dự phòng sau khi đã trả lời, nhanh hơn. Khi primary chết, vài ghi cuối có thể mất: cùng lắm là có người được tô sớm một lần.
  - *nginx* không giữ dữ liệu gì cần sao chép. Hai nginx dùng chung một địa chỉ ảo do keepalived (VRRP) giữ. nginx đang phục vụ chết hoặc treo thì con kia nhận địa chỉ đó.
  - *Ba máy* (`compose.machine.yml`): mỗi máy chạy đủ mọi thứ. Mọi quyết định cần hai máy đồng ý: Kafka chọn leader, Sentinel chọn primary, và máy nào không thấy hai máy kia thì không được giữ địa chỉ chung. Vì vậy một máy bị cô lập không thể tranh quyền với hai máy còn lại.
  - Ba Sentinel theo dõi Redis. Phải có 2 Sentinel đồng ý thì mới thay primary, để một Sentinel bị mất mạng không tự ý thay.
- **HTTPS** (nếu đặt `DOMAIN`): service `certificate` xin và gia hạn chứng chỉ, nginx đọc lại file đó mỗi phút nên không cần khởi động lại và không ai bị ngắt. Trên ba máy, mỗi máy có chứng chỉ và khóa riêng. Let's Encrypt chỉ hỏi được máy đang giữ địa chỉ chung, nên máy đó hỏi lại hai máy kia khi không biết câu trả lời.
- **Theo dõi:** Prometheus hỏi từng node mỗi 5 giây, không qua nginx. App đo hai độ trễ dưới dạng histogram, vì không thể cộng hay lấy trung bình p99 của nhiều node:
  - `canvas_place_seconds`: từ lúc node nhận lệnh tô đến lúc có kết quả, theo từng loại kết quả.
  - `canvas_log_delay_seconds`: từ lúc tô, trên bất kỳ node nào, đến lúc node này đọc được ô đó.
- **Gộp update:** mọi ô được tô trong 100 ms đi chung một frame, nên số lần gửi chỉ phụ thuộc số client.
- **Mỗi ô được xác nhận, và chỉ được tô một lần:** trình duyệt đặt cho mỗi ô một mã ngẫu nhiên, và server trả lời `placed` khi Kafka đã ghi. Chưa có trả lời thì trình duyệt gửi lại ô đó với cùng mã. Mã nằm trong log cùng với ô, nên node nào cũng biết ô đã được ghi hay chưa, kể cả node vừa khởi động. Tô lại lần nữa sẽ đè lên màu người khác vừa vẽ. Hiếm khi một ô vẫn vào log hai lần (xem giai đoạn 13). Mọi node đọc cùng một log nên đều bỏ qua lần thứ hai.
- **Client tự nhận ra kết nối đã chết:** khi không ai vẽ, node gửi một frame rỗng mỗi 4 giây (`canvas.heartbeat`). Client không nhận được gì trong 12 giây thì kết nối lại. Khi đang chờ xác nhận một ô, client gửi một tin rỗng mỗi giây, để biết sớm hơn. Trình duyệt không tự biết, vì một proxy bị treo không đóng kết nối.
- **Client chậm không ảnh hưởng người khác:** mỗi client có hàng đợi và virtual thread gửi riêng. Hàng đợi đầy thì client bị ngắt, sau đó tự kết nối lại và tải snapshot mới.

Cấu hình nằm ở `src/main/resources/application.yml`, metric ở `/actuator/prometheus` (tiền tố `canvas_`), cảnh báo ở `monitoring/alerts.yml`, cách gửi cảnh báo ở cuối `compose.yml`.

## Load test

```bash
# một node
java -Xmx1g -jar target/pixel-canvas-0.0.1-SNAPSHOT.jar --canvas.key-prefix=loadtest --canvas.cooldown=1s --canvas.limits.per-ip=false
CONNECTIONS=1000 PIXELS_PER_SEC=200 loadtest/run.sh

# cụm hai node; thêm RECONNECT=1 khi muốn tắt node giữa chừng
CANVAS_KEYPREFIX=loadtest CANVAS_COOLDOWN=1s CANVAS_LIMITS_PERIP=false docker compose --profile cluster up -d --build --wait
URL=ws://localhost:8090/ws CONNECTIONS=1000 PIXELS_PER_SEC=200 loadtest/run.sh
```

(`./mvnw package` để tạo file jar.) `key-prefix` giúp load test không vẽ lên bức tranh thật.

Load test tốn nhiều RAM. JVM vừa khởi động tốn thêm nhiều CPU cho JIT, nên hãy chạy một lần cho nóng máy rồi mới lấy số. `run.sh` từ chối chạy khi máy còn dưới 5 GB trống và giới hạn k6 ở 3 GB. Với hàng nghìn kết nối, hãy dùng `crowd.sh`: k6 chạy JavaScript cho từng frame nên tự nó thành điểm nghẽn.

```bash
# hàng nghìn người xem, trên cụm hai node đã bật như trên; cần JDK 25
CONNECTIONS=10000 PIXELS_PER_SEC=50 loadtest/crowd.sh
TARGET=app CONNECTIONS=10000 loadtest/crowd.sh      # tất cả vào một node, không qua nginx
```

Nếu cụm đã bật HTTPS (có `DOMAIN` và chứng chỉ) thì `crowd.sh` tự đo qua HTTPS.

`crowd.sh` đo độ trễ của mọi ô ở mọi người xem, báo lỗi nếu có người thiếu một ô, và in CPU và RAM của từng dịch vụ cùng CPU của chính nó. Nếu cả máy gần hết CPU thì đừng tin số đo.

### Baseline, 2026-12-24

App, Redis và k6 chung một máy 8 luồng CPU. Latency tính từ lúc một client gửi ô đến lúc client khác nhận được. Mỗi mức đo một lần, 12-14 giây.

| Kết nối | Ô/giây | Frame/giây cần gửi | p95 | p99 | CPU app | Đạt p99 < 300 ms |
|---:|---:|---:|---:|---:|---:|:--|
| 1000 | 50 | 50.000 | 50 ms | 82 ms | 127% | Có |
| 1000 | 100 | 100.000 | 44 ms | 64 ms | 174% | Có |
| 1000 | 200 | 200.000 | 51 ms | 105 ms | 253% | Có |
| 5000 | 50 | 250.000 | 1643 ms | 2429 ms | 297% | Không |
| 1000 | 500 | 500.000 | 996 ms | 1600 ms | 312% | Không |

CPU 100% là một luồng. Ở hai mức cuối, k6 cũng không gửi kịp số ô yêu cầu, nên chưa kết luận được app hay k6 là điểm nghẽn. Muốn biết chắc cần chạy k6 trên máy khác.

### Tự gây sự cố

```bash
CANVAS_KEYPREFIX=loadtest CANVAS_COOLDOWN=1s CANVAS_LIMITS_PERIP=false \
  docker compose -f compose.yml -f compose.ha.yml --profile cluster up -d --build --wait
loadtest/failover.sh kafka-2 kill       # hoặc pause: treo thay vì chết
loadtest/failover.sh app restart        # cả hai node cùng lúc
```

Script cho 100 người tô, làm hỏng một dịch vụ, rồi đọc log để so với những ô đã được xác nhận. Script báo lỗi nếu có ô bị mất, bị ghi hai lần hoặc không có câu trả lời, hoặc nếu gián đoạn quá 20 giây (`MAX_SILENCE_MS`).

## CI

Mỗi lần push lên `main` hoặc mở pull request, GitHub Actions chạy bốn việc song song (`.github/workflows/ci.yml`):

- **test:** toàn bộ test, với Redis và Kafka thật qua Testcontainers.
- **config:** kiểm tra file compose, cảnh báo, dashboard, script và chính workflow.
- **cluster:** dựng cụm có dự phòng cùng phần theo dõi, giết Redis primary, một broker, rồi nginx đang phục vụ, và khởi động lại mọi node cùng lúc. Đạt khi không mất ô nào, và có email báo sự cố rồi email báo đã hết.
- **machines:** dựng ba máy giả lập, tắt điện một máy, cô lập một máy, rồi xin chứng chỉ HTTPS cho cả ba.

CI không đo hiệu năng: máy của GitHub dùng chung, nên số đo thay đổi theo từng lần chạy.

## Giới hạn đã biết

- Mức 10.000 kết nối được đo trên một máy, với người xem không tải bức tranh ban đầu (500 KB mỗi người). Ngoài thực tế còn có mạng chậm.
- Trình duyệt gửi lại một ô tối đa 30 giây (`canvas.resend`), rồi báo cho người tô. Tải lại trang trong lúc đó thì ô đang chờ bị bỏ, và có thể đã được ghi hoặc chưa.
- Một ô vẫn có thể bị ghi hai lần nếu bản gửi lại tới một node khác khi bản đầu còn đang trên đường vào Kafka. Cooldown che gần hết khoảng này, và chưa lần thử nào gặp.
- Log chỉ có thêm chứ không bớt. Ở 500 ô/giây đo được khoảng 42 byte mỗi ô, trong đó 8 byte là mã của ô. Ghi theo lô lớn thì chỉ khoảng 20 byte (tính ra: 12 byte đo được trước khi có mã, cộng 8).
- Xóa topic Kafka thì phải khởi động lại mọi node.
- Xem lại phải tải toàn bộ lịch sử: 7 byte mỗi ô, tức 35 MB cho 5 triệu ô. Với hàng trăm triệu ô thì cần thêm bản rút gọn.
- Khi mọi node cùng khởi động lại, nginx trả 502 cho trang và API thêm khoảng 2 giây sau khi node đã sẵn sàng. WebSocket thì không bị.
- Cụm có dự phòng chạy hết trên một máy, nên chịu được một tiến trình chết chứ không chịu được cả máy chết. Muốn vậy phải chia ra ít nhất 3 máy.
- `compose.yml` thường chỉ có một Redis và một Kafka. Thiếu một trong hai thì vẫn xem được canvas nhưng không tô được.
- Số bản sao của log được đặt lúc tạo topic. Đổi `canvas.log-replicas` sau đó không thêm bản sao cho topic đã có.
- `uid` vẫn do trình duyệt tự sinh. Khi bật CAPTCHA, mỗi `uid` mới phải giải một lần mỗi giờ. Bot thuê người giải, hoặc vượt được Turnstile, thì vẫn tô được, với tốc độ như một người cho mỗi lần giải.
- Khi bật CAPTCHA, trình duyệt của người tô tải một script của Cloudflare, nên Cloudflare thấy địa chỉ IP của họ. Người chỉ xem thì không. Nếu Cloudflare có sự cố, người đã giải trong vòng một giờ vẫn tô được, người mới thì không.
- Người dùng chung một IP (trường học, mạng di động) dùng chung giới hạn 2 ô/giây.
- Cụm tin header `X-Forwarded-For` từ nginx, nên không được mở cổng của node ra ngoài. Nếu đặt thêm CDN trước nginx thì phải cấu hình để nginx lấy đúng IP của client.

## Giai đoạn 2

### Bước 1: profile baseline (xong)

Đo ở 1000 kết nối, 500 ô/giây, JFR 12 giây. File `.jfr` chứa cả biến môi trường của máy, có thể gồm token, nên không được commit.

| CPU của app | Tỷ lệ |
|:--|---:|
| Ghi socket trong kernel (`writev0`) | 74,7% |
| Phần còn lại của broadcast: đóng frame, khóa, buffer | 22,8% |
| Redis | 1,2% |
| JSON | 0,2% |
| Khác | 1,1% |

- Gần như toàn bộ chi phí là *số lần gửi*, nên phải giảm số lần gửi trước.
- JSON không phải điểm nghẽn CPU. Binary vẫn đáng làm, nhưng để giảm băng thông.
- GC dừng tổng cộng 145 ms trong 12 giây, chưa phải vấn đề.
- CPU cả máy ở mức khoảng 100%: app và k6 đang tranh nhau CPU.

Đo lại: chạy app và load test như trên, rồi khi tải đã ổn định:

```bash
jcmd <pid> JFR.start settings=profile duration=12s filename=/tmp/p.jfr jdk.CPUTimeSample#enabled=true jdk.InitialEnvironmentVariable#enabled=false
jfr view cpu-time-hot-methods /tmp/p.jfr
```

### Bước 2: gộp update mỗi 100 ms (xong)

| Kết nối | Ô/giây | p99 trước | p99 sau | CPU app trước | CPU app sau |
|---:|---:|---:|---:|---:|---:|
| 1000 | 50 | 82 ms | 125 ms | 127% | 50% |
| 1000 | 200 | 105 ms | 141 ms | 253% | 49% |
| 1000 | 500 | 1600 ms | 131 ms | 312% | 85% |
| 5000 | 50 | 2429 ms | 203 ms | 297% | 89% |

- Ở tải thấp, p99 tăng khoảng 40 ms: đó là giá của việc chờ gộp.
- Ở tải cao, mọi mức đều đạt mục tiêu 300 ms.
- Mỗi mức đo một lần, 12-14 giây, k6 chung máy với app.

### Bước 3: frame binary (xong)

| Kết nối | Ô/giây | Dữ liệu trước | Dữ liệu sau | p99 trước | p99 sau | CPU app trước | CPU app sau |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1000 | 50 | 37 MB | 2,3 MB | 125 ms | 109 ms | 50% | 31% |
| 1000 | 200 | 140 MB | 7,6 MB | 141 ms | 114 ms | 49% | 70% |
| 1000 | 500 | 345 MB | 19 MB | 131 ms | 115 ms | 85% | 63% |
| 5000 | 50 | 231 MB | 13 MB | 203 ms | 191 ms | 89% | 131% |

- Dữ liệu gửi đi giảm 16-18 lần. Không mất ô nào (`pixels_lost` = 0).
- CPU dao động cả hai chiều, nên chưa kết luận được gì. Điều này khớp với profile ở bước 1: chi phí nằm ở số lần gửi, và bước này không đổi số lần gửi.
- p99 thấp hơn một chút, nhưng cách đo cũng đã đổi: frame không còn mang giờ gửi, nên k6 tự nhớ giờ tô và chỉ đo các ô do cùng VU tô. Đừng coi đó là cải thiện chắc chắn.
- "Dữ liệu" là tổng k6 nhận trong cả lần chạy. Mỗi mức đo một lần.

### Bước 4: profile lại (xong)

CPU phần Java của app, JFR 12 giây:

| | 1000 kết nối, 500 ô/giây | 5000 kết nối, 50 ô/giây |
|:--|---:|---:|
| Ghi socket trong kernel | 37,8% | 60,1% |
| WebSocket: đóng frame, khóa, buffer | 8,6% | 14,1% |
| Virtual thread và hàng đợi của client | 13,7% | 13,3% |
| Redis client | 25,9% | 5,5% |
| Gom ô và tạo frame | 2,0% | 5,4% |
| Khác | 12,0% | 1,6% |

- App chỉ dùng 63% và 92% của **một** luồng CPU, trong khi ở bước 1 là 312% và 297%.
- JFR không thấy JIT compiler. Tính theo luồng của hệ điều hành, JIT chiếm 29% và 11% CPU của app trong các lần đo này.
- **Tìm được một lỗi:** script Lua nạp từ file khiến Spring kiểm tra file trên đĩa ở mỗi lần tô ô. Sau khi đọc script một lần lúc khởi động, lượng cấp phát ở mức 500 ô/giây giảm từ 1026 xuống 275 MB trong 12 giây.
- Sau khi sửa, trên JVM đã nóng, app dùng 41-43% một luồng (đo hai lần). Một phần mức giảm từ 63% là nhờ JIT đã xong việc, không phải nhờ sửa lỗi.
- p99 của ba lần đo sau khi sửa là 148, 266 và 118 ms. Dao động lớn vì máy chạy chung với k6 và các chương trình khác.

Chi phí còn lại chủ yếu là gửi một frame cho mỗi client, tức là việc bắt buộc phải làm. Tối ưu thêm trên một node không còn đáng.

## Giai đoạn 3: nhiều node (xong)

Hai node sau nginx, tất cả chung một máy với k6. Mỗi mức đo một lần, 14 giây.

| Kết nối | Ô/giây | p99 | Ô bị mất | CPU node 1 / node 2 | CPU nginx |
|---:|---:|---:|---:|---:|---:|
| 1000 | 500 | 119 ms | 0 | 70% / 76% | 22% |
| 5000 | 50 | 184 ms | 0 | 61% / 61% | 125% |

- p99 tương đương một node (114 và 185 ms ở bước 4), nên đi qua Kafka không làm chậm đáng kể.
- Ở 5000 kết nối mỗi node nhẹ hơn, nhưng nginx giờ là phần tốn CPU nhất vì mọi frame đều đi qua nó.
- Ở 1000 kết nối thì tổng CPU cao hơn một node: mỗi node đều phải đọc và đóng gói mọi ô.
- Kiểm tra tính đúng đắn: 4 trình duyệt vào giữa lúc cụm chịu tải 500 ô/giây. Khi tải dừng, cả 4 khớp với Redis ở toàn bộ 1.000.000 ô.

## Giai đoạn 4: độ bền (xong)

Trước đó mỗi ô được ghi vào Redis rồi mới vào Kafka. Nếu hỏng ở giữa, ô nằm trên canvas mà người khác không thấy. Giờ chỉ ghi một nơi là Kafka.

Thử trên cụm hai node, 2000 kết nối, 200 ô/giây:

| Sự cố | Ô đã gửi | Bị từ chối (có báo) | Có trong log | Mất âm thầm |
|:--|---:|---:|---:|---:|
| `docker kill` một node | 4378 | 0 | 4376 | 2 |
| Xóa sạch Redis, sau đó dừng Kafka 6 giây | 5192 | 1139 | 4053 | 0 |

- **Giết node:** 1000 client bị ngắt đều kết nối lại sang node kia, p99 là 1,0 giây. Hai ô bị mất đang trên đường tới node vừa chết. Node bật lại mất khoảng 9 giây để sẵn sàng.
- Sau mỗi sự cố, canvas của hai node giống hệt nhau.
- **Dựng lại từ log:** 5 triệu ô trong 2,1 giây, ra canvas giống hệt bản dùng checkpoint.

Hiệu năng khi không có sự cố, k6 chung máy, 12 giây:

| Kết nối | Ô/giây | p99 giai đoạn 3 | p99 giai đoạn 4 |
|---:|---:|---:|---:|
| 1000 | 500 | 119 ms | 121 ms |
| 5000 | 50 | 184 ms | 191 ms |

## Giai đoạn 5: tính năng

### Tua lại lịch sử (xong)

Nút "Xem lại" phát toàn bộ lịch sử trong 20 giây, chia đều theo số ô thay vì theo thời gian, để không phải ngồi chờ những lúc không ai vẽ. Canvas thật vẫn được cập nhật ở phía sau trong lúc xem.

Đo với 5 triệu ô (51 khúc), Chrome chung máy với cụm hai node:

| | Thời gian |
|:--|---:|
| Mở lần đầu, mọi khúc đọc từ Kafka | 1,9 giây |
| Người tiếp theo, mọi khúc lấy từ cache của nginx | 0,24 giây |
| Tua tới cuối, rồi tua lui về giữa | 22 ms và 7 ms |

Phát tới cuối cho ra canvas giống hệt canvas thật.

### Chống bot (xong)

`loadtest/bot.js` giả 200 người dùng từ một máy, mỗi người tô ngay khi hết cooldown, và giả IP trong header `X-Forwarded-For`. Tấn công 20 giây vào cụm hai node:

| | Ô bot tô được | Kết nối bị từ chối |
|:--|---:|---:|
| Tắt giới hạn theo IP | 595 | 0 |
| Bật giới hạn theo IP | 50 | 149 |

Trong cả hai lần, một người dùng thật ở IP khác vẫn tô được bình thường. Ở 1000 kết nối và 500 ô/giây (tắt giới hạn theo IP), p99 là 121-145 ms, không thấy chậm đi so với giai đoạn 4.

```bash
docker run --rm -i --network pixel-canvas_default -e URL=ws://nginx/ws grafana/k6:2.4.0 run - < loadtest/bot.js
```

### Heatmap (xong)

Nút "Heatmap" thay bức tranh bằng bản đồ số lần tô: càng đậm là càng được tô nhiều, trắng là chưa ai tô. Thang màu là thang log, vì vài khối nóng nhất được tô gấp hàng nghìn lần các khối khác. Số liệu tự cập nhật sau mỗi 5 giây.

Đo với 1 triệu ô, Chrome chung máy với cụm hai node:

| | |
|:--|---:|
| Từ lúc bấm nút đến khi hiện heatmap | 53 ms |
| Kích thước `/api/heatmap` | 27 KB |
| nginx trả lời từ cache | khoảng 0,5 ms |
| p99 ở 1000 kết nối, 500 ô/giây (đo hai lần) | 124 và 127 ms |

- p99 không chậm đi so với trước khi có heatmap (121-145 ms).
- **Đếm đúng một lần:** sau hai lần load test, tổng số đếm trên mỗi node là 1.029.980, bằng đúng số ô đã ghi. Khởi động lại cả hai node từ checkpoint, số đếm của từng khối vẫn y nguyên.

## Giai đoạn 6: dự phòng cho Kafka và Redis (xong)

100 người tô, tổng cộng 50 ô/giây, mỗi tình huống chạy khoảng 40 giây, đo 1-2 lần. "Gián đoạn" là khoảng thời gian dài nhất mà có người xem không thấy ô mới nào.

| Sự cố | Gián đoạn, cấu hình ban đầu | Gián đoạn, sau khi chỉnh |
|:--|---:|---:|
| Kafka: giết broker đang là leader | 11 giây | 4 giây |
| Kafka: giết broker vừa là leader vừa là controller | | 7-8 giây |
| Kafka: leader bị treo | 28 giây * | 3 giây |
| Kafka: giết một broker khác | 3 giây * | 3 giây |
| Redis: giết primary | không tự hồi phục | 8 giây |
| Redis: primary bị treo | không tự hồi phục | 9 giây |
| Giết 2 trong 3 broker | | tới khi có lại broker thứ hai |

\* Đã cho Kafka phát hiện broker chết sau 3 giây, nhưng client chưa chỉnh. Ba dòng "giết một broker khác" và Redis được đo trước lần chỉnh client Kafka cuối cùng.

Không mất ô nào đã báo là tô xong: trong loạt đo cuối (5 sự cố Kafka), app báo 5700 ô thành công và log có đúng 5700. Khi chỉ còn một broker, hệ thống từ chối ô mới thay vì ghi vào một bản duy nhất.

**Có bản dự phòng chưa đủ: phần lớn thời gian gián đoạn nằm ở client.** Những lỗi chỉ lộ ra khi thử thật:

- **Sentinel không bầu được primary mới.** Docker xóa tên của container đã chết khỏi DNS, và Sentinel bị treo mỗi lần tra tên đó. Giờ các tên có địa chỉ cố định.
- **Redis bị treo nguy hiểm hơn Redis chết.** Kết nối không đứt, nên app cứ bám vào primary cũ dù Sentinel đã thay nó. Giờ Lettuce nghe thông báo từ Sentinel (`read-from: upstream`).
- **Redis cũ không khởi động lại được,** vì nó tự ghi danh sách module vào file cấu hình rồi image lại nạp thêm lần nữa.
- **Client Kafka chờ broker đã chết** tới 30 giây (`request.timeout.ms`), hoặc mải thử kết nối lại mà không hỏi broker khác xem ai là leader mới.
- **Bỏ cuộc sớm hơn thời gian Kafka chuyển leader** thì người tô nhận báo lỗi cho những ô thật ra vẫn được ghi. Cụm này chờ 8 giây thay vì 4.

Với Redis, Sentinel chỉ mất khoảng 4 giây; phần còn lại là Lettuce dựng lại danh sách node.

## Giai đoạn 7: theo dõi bằng Prometheus và Grafana (xong)

Dashboard đi từ ngoài vào trong: người dùng thấy gì, rồi Kafka và Redis, rồi việc gửi frame, cuối cùng là máy ảo Java. Sáu cảnh báo cũng chia như vậy: hai cái về điều người dùng nhận ra, bốn cái về thứ sắp gây sự cố.

Thử bằng `loadtest/failover.sh` trên cụm có dự phòng, với 100 người tô:

| Sự cố | Cảnh báo đã bật |
|:--|:--|
| Giết Redis primary | `PaintingFails`, `RedisDown` |
| Giết broker giữ log | `LogNotFullyReplicated`, `PaintingIsSlow` |
| Giết một node | `NodeMissing` |

**Phần theo dõi cũng phải được thử bằng sự cố thật.** Lần thử đầu, nó bị mù đúng lúc cần nhất:

- **Redis chết nhưng không có cảnh báo.** `redis_exporter` chờ Redis lâu hơn thời gian Prometheus chờ exporter, nên thay vì "chết" thì chỉ có một khoảng trống. Giờ nó chỉ chờ 2 giây.
- **`kafka-exporter` ngừng trả lời suốt 30 giây, từ lúc một broker chết đến khi broker đó sống lại.** Giờ app tự hỏi Kafka mỗi 5 giây. Nếu không hỏi được thì báo 0 bản, để cảnh báo bật thay vì im lặng.
- **Node chết thì biến mất khỏi danh sách** chứ không báo "down", nên cảnh báo phải đếm số node còn lại.

**Đo không làm app chậm đi.** Ở 1000 kết nối và 500 ô/giây trên cụm thường, p99 là 131 và 132 ms (đo hai lần), nằm trong khoảng trước đây (121-145 ms), và không cảnh báo nào bật nhầm. Trong đó phía server chỉ chiếm khoảng 30 ms (p99 từ lúc tô đến lúc các node đọc được ô); phần lớn còn lại là chờ gộp 100 ms.

## Giai đoạn 8: gửi cảnh báo qua email (xong)

Prometheus phát hiện sự cố, Alertmanager gộp các cảnh báo rồi gửi email. Có một thư khi sự cố bắt đầu và một thư khi đã hết. Nếu có cảnh báo mới trong lúc đó, thư tiếp theo tới sau ít nhất 30 giây.

Thử trên cụm có dự phòng, với 100 người tô:

| Sự cố | Tiêu đề các thư nhận được |
|:--|:--|
| Giết Redis primary | `PaintingFails`, rồi `RedisDown PaintingIsSlow`, rồi "đã hết sự cố" |
| Giết broker Kafka | `LogNotFullyReplicated`, rồi `PaintingIsSlow`, rồi "đã hết sự cố" |
| Tắt hộp thư, rồi giết một node | Chưa có thư nào. 4 giây sau khi bật lại hộp thư: `AlertsNotDelivered NodeMissing` |

Những điều chỉ lộ ra khi thử thật:

- **Mỗi lần bật cụm đều có thư báo nhầm `NodeMissing`,** vì Prometheus chạy trước khi các node sẵn sàng. Giờ cảnh báo này chờ 1 phút. Mất một node không gấp, vì node kia vẫn phục vụ.
- **Cảnh báo không gửi được thì cũng không thể báo qua email.** `AlertsNotDelivered` hiện trên dashboard, khoảng 30 giây sau khi hộp thư hỏng. Nó đếm từng lần thử, vì `alertmanager_notifications_failed_total` chỉ tăng khi mọi lần thử đều đã thất bại.

Prometheus, Alertmanager và cụm chạy chung một máy, nên máy chết thì không có thư nào. Muốn biết điều đó cần một dịch vụ theo dõi từ bên ngoài.

## Giai đoạn 9: dự phòng cho nginx (xong)

100 người tô, tổng cộng 50 ô/giây, mỗi tình huống đo 1-2 lần:

| Sự cố | Gián đoạn | Ô đã gửi | Ô bị mất |
|:--|---:|---:|---:|
| Giết nginx đang phục vụ | 2,7 giây | 1391 | 2 |
| nginx đang phục vụ bị treo | 4,4-4,6 giây | 1156 và 1150 | 170 và 190 |

Cả 100 người đều tự kết nối lại. Riêng việc chuyển địa chỉ mất khoảng 1,9 giây, hoặc 4 giây nếu chỉ các tiến trình worker của nginx bị treo.

**Có nginx thứ hai chưa đủ: người chỉ ngồi xem không biết kết nối đã chết.** Thử với hai tab Chrome không vẽ gì, rồi treo nginx đang phục vụ:

| | Sau khi nginx bị treo |
|:--|:--|
| Không có heartbeat | Sau 20 giây vẫn ghi "Đã kết nối", và không thấy ô mới người khác vẽ |
| Có heartbeat | Kết nối lại sau 12,8 giây, và thấy ô mới |

Người đang vẽ thì nhận ra sớm hơn: ô tiếp theo họ gửi sẽ tới nginx mới, nginx này không biết kết nối đó nên từ chối ngay.

Mất nginx dự phòng thì không ai nhận ra, nhưng lần hỏng sau sẽ làm sập cả trang. Vì vậy cảnh báo `NginxDown` gửi thư sau khoảng 1 phút.

## Giai đoạn 10: xác nhận từng ô (xong)

Trước đó server chỉ trả lời khi từ chối, nên ô nằm trên một kết nối vừa chết bị mất mà người tô không biết. Khi Redis hoặc Kafka có sự cố, người tô phải tự tô lại.

100 người tô, tổng cộng 50 ô/giây, mỗi tình huống đo một lần:

| Sự cố | Ô đã gửi | Được xác nhận | Có trong log | Bị ghi hai lần | Gián đoạn |
|:--|---:|---:|---:|---:|---:|
| nginx đang phục vụ bị treo | 1165 | 1165 | 1165 | 0 | 3,9 giây |
| Giết một node | 1231 | 1231 | 1231 | 0 | 1,0 giây |
| Giết Redis primary | 814 | 814 | 814 | 0 | 8,3 giây |
| Giết một broker Kafka | 1180 | 1180 | 1180 | 0 | 3,4 giây |
| Broker Kafka giữ log bị treo | 1054 | 1054 | 1054 | 0 | 8,0 giây |

- Ở giai đoạn 9, treo nginx làm mất 170-190 ô. Lần này 100 ô phải gửi lại. Phần lớn trong số đó đã nằm trong log và chỉ mất câu trả lời: không có mã thì chúng đã bị tô hai lần.
- Khi Redis chết, trước đây khoảng 400 ô bị từ chối. Giờ chúng chỉ đến muộn.
- **Chờ xác nhận suýt làm hệ thống phục hồi chậm hơn.** Ở lần thử đầu, treo nginx gây gián đoạn 13,5 giây thay vì 4,4. Hệ điều hành vẫn nhận dữ liệu hộ một nginx bị treo, và client đang chờ thì không gửi gì thêm, nên không ai phát hiện kết nối đã chết. Vì vậy client gửi thêm tin rỗng mỗi giây trong lúc chờ.
- **Không chậm đi:** ở 1000 kết nối và 500 ô/giây trên cụm thường, p99 là 121 và 125 ms (đo hai lần), so với 131-132 ms ở giai đoạn 7.

Thử bằng Chrome: treo nginx rồi tô ngay một ô. Trình duyệt nối lại sau 2,9 giây, tự gửi lại ô đó, và người khác thấy nó.

## Giai đoạn 11: CAPTCHA (xong)

Giới hạn theo IP không chặn được bot có nhiều IP. Thử bằng `loadtest/bot.js`: 200 người dùng giả tấn công 10 giây, tắt giới hạn theo IP để giả lập mỗi người một IP, cooldown 1 giây:

| | Ô bot tô được |
|:--|---:|
| Không có CAPTCHA | 1977 |
| Có CAPTCHA | 0 |

Trong Chrome, với widget thật và khóa thử của Cloudflare: từ lúc bấm tô ô đầu tiên đến khi ô hiện ra mất 2,1 giây, và người tô không phải bấm thêm gì. Các ô sau không bị hỏi. Giấy phép hết hạn thì bị hỏi lại, và ô đang chờ tự được gửi đi.

- **Một token chỉ đổi được một giấy phép.** Theo tài liệu, Turnstile cần vài giây mới nhận ra token đã dùng. Trong lúc đó một lần giải đủ cho vô số người dùng giả, nên server tự nhớ các token đã dùng trong 5 phút.
- **Lỗi cấu hình không bị đổ cho người dùng.** Khóa bí mật sai hoặc Cloudflare không trả lời thì trang báo "chưa kiểm tra được", và cảnh báo `CaptchaUnavailable` gửi thư.
- **Token bịa cũng tốn một request tới Cloudflare,** nên nginx giới hạn mỗi địa chỉ 30 lần liền một lúc, rồi 30 lần mỗi phút.

Chưa thử với khóa thật.

## Giai đoạn 12: 10.000 người xem (xong)

Cụm hai node sau nginx, 50 ô/giây, công cụ đo chạy chung máy (4 nhân, 8 luồng). Mỗi lần đo 12 giây, sau khi JVM đã nóng:

| 10.000 người xem | p99, đo ba lần | Node chịu được cả 10.000 người? |
|:--|---:|:--|
| Trước khi chỉnh | 252, 305 và 374 ms | Không, hết bộ nhớ |
| Sau khi chỉnh | 187, 186 và 185 ms | Có, p99 200 ms |

Trong mọi lần đo trên cụm, từng người xem đều nhận đủ từng ô (6 triệu lượt mỗi lần). CPU cả máy khoảng 570% trên 800%, trong đó nginx 200%, mỗi node khoảng 110% và công cụ đo 95%.

Lần đo đầu tiên đạt 252 ms, dưới mục tiêu 300 ms. Chỉ khi đo lại và thử dồn mọi người vào một node mới thấy hai vấn đề:

- **Một node chết sẽ kéo node còn lại chết theo.** Mỗi kết nối tốn 58 KB heap, phần lớn là năm bộ đệm 8 KB của Tomcat gần như luôn rỗng. Giảm chúng xuống 1 KB thì còn khoảng 19 KB. Giờ 10.000 người ùa vào một node trong 2 giây cũng không sao, vẫn với 512 MB heap.
- **Dọn rác dừng cả node tới 0,3 giây.** Khi có dưới 2 GB RAM, Java tự chọn bộ dọn rác Serial. Trên một node với 10.000 người:

| Bộ dọn rác | p99 | Dừng lâu nhất |
|:--|---:|---:|
| Serial | 480 ms | 308 ms |
| G1 (đang dùng) | 242 ms | 79 ms |
| ZGC | 246 ms | không đo, tốn thêm khoảng 115 MB RAM |

Ngoài ra, node hết bộ nhớ trước đây bị treo dở mà không thoát. Giờ nó thoát ngay để Docker khởi động lại.

## Giai đoạn 13: ba máy (xong, trên máy giả lập)

Ba máy giả lập (`loadtest/machines.sh`), mỗi máy chạy đủ mọi thứ. 100 người tô, tổng cộng 50 ô/giây, mỗi tình huống đo một lần với cấu hình cuối cùng:

| Sự cố | Máy đó đang giữ | Ô đã gửi | Mất | Tô hai lần | Gián đoạn |
|:--|:--|---:|---:|---:|---:|
| Mất điện | Địa chỉ chung | 1113 | 0 | 0 | 3,5 giây |
| Mất điện | Redis primary, leader và controller của Kafka | 715 | 0 | 0 | 10,7 giây |
| Đứt mạng | Địa chỉ chung, leader của Kafka, Redis primary | 666 | 0 | 0 | 9,1 giây |
| Mất điện | Địa chỉ chung, Redis primary, controller của Kafka | 815 | 0 | 0 | 7,9 giây |
| Hai máy kia không thấy nó, nhưng người dùng thấy | Địa chỉ chung | 1008 | 0 | 0 | 5,1 giây |
| Như trên | Không giữ địa chỉ chung | 928 | 0 | 0 | 13,7 giây |

Ở dòng thứ năm có 14 ô bị từ chối, và người tô được báo. Dòng cuối lâu nhất vì người đang nối vào node trên máy đó phải chờ 12 giây im lặng mới biết kết nối đã chết.

- **Cả ba máy cùng mất điện:** có điện lại thì 12 giây sau trang chạy, không cần làm gì, và bức tranh giống hệt.
- **Hai máy chết:** trang tắt hẳn. Máy còn lại không biết mình là máy cuối cùng hay chỉ bị cô lập, nên nó không được phép giữ địa chỉ chung. Bật thêm một máy thì 5 giây sau trang chạy lại.
- **Mỗi máy tự theo dõi cả ba,** và ba Alertmanager báo cho nhau thư nào đã gửi. Tắt điện một máy thì vẫn có thư, và mỗi thư chỉ đến một lần.

Bốn lỗi chỉ lộ ra khi cả một máy hỏng:

- **Một ô vào log hai lần.** Máy chết đúng lúc Kafka đã nhận ô nhưng chưa chép đủ bản. Lúc đó chưa node nào đọc được nó, nên node nhận lần gửi lại tưởng là chưa có. Không chặn được lúc ghi, nên giờ mọi node bỏ qua mã đã gặp khi đọc log. Heatmap và phần tua lại lịch sử cũng vậy.
- **Một máy bị cô lập làm sập cả trang.** Nó tưởng hai máy kia đã chết nên giành địa chỉ chung, và không ai tô được nữa. Giờ máy không thấy máy nào khác thì phải bỏ địa chỉ đó.
- **Mọi người bị ngắt kết nối hai lần:** khi máy đứt mạng, rồi lần nữa khi nó có mạng lại và đòi địa chỉ về. Giờ chỉ còn một lần.
- **Cài lần đầu, máy thứ nhất không chạy được,** vì Docker Compose bỏ cuộc trong lúc chờ Kafka, mà Kafka thì chờ hai máy kia.

Chưa kiểm tra được trên máy giả lập:

- Độ trễ của mạng thật và giờ lệch nhau: ba máy giả lập dùng chung một đồng hồ, một ổ đĩa và một CPU.
- Mất điện thật: Kafka trả lời khi ít nhất hai máy có ô trong RAM, chưa chắc đã xuống đĩa. Cả ba máy mất điện cùng một lúc có thể mất vài giây cuối. Nên cắm chúng vào các nguồn điện khác nhau.

Máy vừa có mạng lại còn giữ bức tranh cũ trong khoảng nửa giây. Ai mở trang đúng lúc đó và gặp đúng máy đó có thể thiếu vài ô cho đến khi tải lại trang.

## Giai đoạn 14: HTTPS (xong, với chứng chỉ thử)

Thử với Pebble, máy chủ thử nghiệm của Let's Encrypt.

| 1000 kết nối, 500 ô/giây, đo hai lần | p99 | CPU nginx | RAM nginx thêm cho mỗi kết nối |
|:--|---:|---:|---:|
| HTTP | 125 và 121 ms | 39-44% | khoảng 32 KB |
| HTTPS | 129 và 124 ms | 49-53% | khoảng 77 KB |

- **Ba máy đều có chứng chỉ riêng** ngay lần xin đầu tiên, dù chỉ máy giữ địa chỉ chung nhận được câu hỏi của Let's Encrypt.
- **Tắt điện máy đang phục vụ:** 1126 ô đã gửi, 0 ô mất, gián đoạn 3,5 giây, như với HTTP.
- **Thay chứng chỉ khi đang có người xem:** kết nối vẫn giữ nguyên, người vào sau nhận chứng chỉ mới.
- **Chrome:** mở `http://` thì được chuyển sang `https://`, tải được bức tranh và hiện "Đã kết nối".
- **WebSocket chỉ nhận trang của chính mình.** Node phải biết người dùng đang dùng HTTPS, nếu không nó từ chối luôn cả trang thật. Vì vậy nginx gửi kèm giao thức và cổng.
- Chứng chỉ được gia hạn khi còn một phần ba thời hạn. Còn dưới 10 ngày mà chưa gia hạn được thì cảnh báo `CertificateExpires` gửi thư.

Chưa thử: tên miền thật với Let's Encrypt.

## Giai đoạn 15: 10.000 người qua HTTPS (xong)

Đo như giai đoạn 12: cụm hai node, 50 ô/giây, công cụ đo chạy chung máy, mỗi lần 12 giây. Cả hai dòng dùng cấu hình cuối cùng:

| 10.000 người xem | p99 từng lần đo | CPU nginx | RAM nginx |
|:--|---:|---:|---:|
| HTTP | 183 và 185 ms | 192-197% | 315 MB |
| HTTPS | 210, 195 và 198 ms | 227-235% | 658 MB |

Trong mọi lần đo, từng người xem đều nhận đủ từng ô. CPU cả máy khi đo HTTPS là 608-636% trên 800%.

Mục tiêu 300 ms đạt ngay từ lần đo đầu. Nhưng cho mọi người cùng vào một lúc, rồi khởi động lại mọi node, thì lộ ra ba lỗi. Hai lỗi sau có cả khi dùng HTTP:

- **nginx đọc lại chứng chỉ quá thường xuyên.** Bộ nhớ đệm chỉ có một chỗ, mà chứng chỉ và khóa cần hai chỗ, nên chúng đẩy nhau ra. Sửa xong, RAM của nginx giảm từ 778 MB xuống 658 MB.
- **Cùng vào một lúc thì hàng nghìn người bị từ chối.** Hàng chờ của Tomcat chỉ có 100 chỗ. Trong ba lần thử, chỉ 3997, 8233 và 9424 người trên 10.000 vào được. Với 4096 chỗ, cả 10.000 người vào được, cả ba lần.
- **Sau khi mọi node khởi động lại, người xem quay lại rất chậm.** nginx thử một node vừa hỏng bằng một kết nối mỗi 2 giây, cho đến khi có kết nối kết thúc, mà WebSocket thì không kết thúc. Sau hơn 30 giây, mới khoảng 9 trên 1000 người vào lại được. Giờ cả 1000 người vào lại sau 11,6 giây, tính từ lúc bắt đầu khởi động lại. CI kiểm tra lỗi này ở mỗi lần push.

Qua HTTPS, 10.000 người cần 7-11 giây để vào hết, so với khoảng 1 giây qua HTTP. Phần lớn thời gian đó do chính công cụ đo phải mã hóa cho 10.000 người, nên chưa biết nginx nhận được nhanh đến đâu.

## Có thể làm tiếp

- Chạy trên ba máy thật, với tên miền thật.
