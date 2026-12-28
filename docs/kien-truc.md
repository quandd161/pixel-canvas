# Pixel Canvas: kiến trúc và luồng hoạt động

## Tóm tắt

Pixel Canvas là một bức tranh chung 1000 × 1000 ô. Ai mở trang cũng xem được ngay, và tô được một ô sau mỗi 5 giây. Với 10.000 người xem cùng lúc, 99% số lượt nhận ô mới mất không quá khoảng 0,2 giây.

Cả hệ thống dựa trên ba ý tưởng:

1. **Một cuốn nhật ký là sự thật duy nhất.** Mỗi ô được tô là một dòng ghi thêm vào log của Kafka. Ô nằm trong log thì được tính là đã tô, và dòng ghi sau thắng dòng ghi trước.
2. **Mỗi node tự dựng bức tranh bằng cách đọc log.** Các node đọc cùng một log theo cùng thứ tự, nên luôn ra cùng một bức tranh mà không cần hỏi nhau.
3. **Mỗi ô có một mã riêng.** Không nhận được câu trả lời thì trình duyệt gửi lại với đúng mã đó. Ô không bị mất, và cũng không bị tô hai lần.

Các từ dùng trong tài liệu:

| Từ | Nghĩa |
| --- | --- |
| Node | Một tiến trình của ứng dụng Java. Có thể chạy nhiều node giống hệt nhau. |
| Log | Cuốn nhật ký trong Kafka: chỉ ghi thêm vào cuối, không sửa, không xóa. |
| Offset | Số thứ tự của một dòng trong log. |
| Broker | Một máy chủ Kafka. Nhiều broker thì mỗi dòng có nhiều bản sao. |
| Snapshot | Cả bức tranh tại một thời điểm, 500 KB. |
| Checkpoint | Snapshot lưu trong Redis kèm offset, để node khởi động nhanh. |
| Frame | Một gói tin gửi qua WebSocket, chứa các ô vừa được tô. |
| p99 | 99% số lượt đo nhanh hơn con số này. |

## Bức tranh tổng thể

Các node không nói chuyện với nhau. Chúng chỉ cùng ghi vào và cùng đọc từ một log, nên thêm node chỉ là thêm một người đọc.

![Trình duyệt nối qua nginx tới các node; node hỏi Redis, ghi ô vào Kafka, rồi mọi node đọc lại từ Kafka](images/architecture.png)

Node vừa nhận lệnh tô cũng chờ đọc lại ô đó từ log rồi mới gửi cho người xem. Vì vậy người xem ở mọi node nhận các ô theo cùng một thứ tự.

Quanh phần lõi này còn vài phần phụ, bật thêm khi cần:

| Phần phụ | Để làm gì | Có trong |
| --- | --- | --- |
| Sentinel | Chọn Redis khác khi Redis chính chết | Cụm có dự phòng, ba máy |
| keepalived | Chuyển địa chỉ chung sang nginx khác | Cụm có dự phòng, ba máy |
| certificate (lego) | Xin và gia hạn chứng chỉ HTTPS | Khi đặt `DOMAIN` |
| Cloudflare Turnstile | CAPTCHA cho người tô | Khi đặt hai khóa CAPTCHA |
| Prometheus, Grafana, Alertmanager | Theo dõi và gửi email cảnh báo | `--profile monitoring` |

## Dữ liệu nằm ở đâu

Chỉ log trong Kafka là không được mất. Mọi thứ còn lại đều dựng lại được từ log, hoặc mất đi cũng không ảnh hưởng tới bức tranh.

| Nơi lưu | Nội dung | Giữ bao lâu | Nếu mất |
| --- | --- | --- | --- |
| Kafka, topic `canvas-pixels` | Mỗi dòng: mã ô (8 byte), vị trí và màu (4 byte), giờ tô | Mãi mãi | Mất bức tranh |
| RAM của mỗi node | Bức tranh, số đếm heatmap, mã các ô trong 60 giây gần nhất | Khi node còn chạy | Đọc lại từ log |
| Redis, `canvas:checkpoint:2` | Bức tranh, số đếm heatmap và offset | Ghi đè mỗi 5 giây nếu có ô mới | Node khởi động chậm hơn |
| Redis, `canvas:cooldown:…` | Người này vừa tô | 5 giây | Có người được tô sớm một lần |
| Redis, `canvas:address:…` | Mức dùng của một địa chỉ IP | Tối đa khoảng 10 giây | Giới hạn tính lại từ đầu |
| Trình duyệt | `uid` tự sinh, giấy phép CAPTCHA | Tới khi xóa dữ liệu trang | Được coi là người mới |

### Một ô được mã hóa thế nào

Vị trí và màu gộp thành một số: `(y × 1000 + x) × 16 + màu`. Ví dụ ô x = 250, y = 3, màu 5 có vị trí 3250 và thành số 52005, tức ba byte `00 CB 25`. Frame gửi tới trình duyệt chỉ là các nhóm ba byte như vậy nối nhau.

Trong RAM, mỗi ô chỉ cần 4 bit vì có 16 màu. Vì vậy cả bức tranh một triệu ô vừa trong 500 KB.

### Vì sao log chỉ có một partition

Kafka chỉ bảo đảm thứ tự trong cùng một partition. Hai người tô cùng một ô thì phải có một thứ tự duy nhất, để mọi node đồng ý ai tô sau. Chia thêm partition cũng không giảm tải, vì node nào cũng phải đọc tất cả.

### Node khởi động ra sao

1. Lấy checkpoint từ Redis. Không có thì bắt đầu với bức tranh trắng ở đầu log.
2. Lùi lại ít nhất 60 giây trong log, để nhớ lại mã của các ô gần đây.
3. Đọc log tới cuối. Đọc lại một ô không làm sai bức tranh, và ô đã có trong checkpoint không bị đếm thêm vào heatmap.
4. Chỉ khi đã đọc hết mới mở cổng nhận người dùng, nên không ai thấy bức tranh cũ.

Không có checkpoint, node dựng lại 5 triệu ô trong 2,1 giây.

## Luồng 1: mở trang và xem trực tiếp

Trình duyệt đăng ký nhận ô mới trước, rồi mới tải bức tranh. Làm ngược lại thì các ô được tô trong lúc tải sẽ bị sót.

1. Trình duyệt tải trang, rồi mở WebSocket tới `/ws?uid=…`. nginx chọn node đang có ít kết nối nhất.
2. Node ghi tên người xem vào danh sách, rồi gửi `hello`: kích thước tranh, thời gian chờ giữa hai ô, nhịp heartbeat.
3. Ngay sau `hello`, node gửi lại mọi ô của 10 giây gần nhất trong một frame.
4. Trình duyệt tải bức tranh ở `/api/canvas`. Frame đến trong lúc này được cất sang một bên.
5. Tải xong, trình duyệt vẽ bức tranh, áp dụng các frame đã cất theo thứ tự, rồi hiện “Đã kết nối”.
6. Từ đó, cứ mỗi 100 ms có ô mới thì node gửi một frame cho tất cả.

### Vì sao gửi lại 10 giây

nginx giữ bức tranh trong cache 1 giây. Nghìn người vào cùng lúc thì node chỉ phải trả lời khoảng một lần mỗi giây. Đổi lại, bức tranh trong cache có thể thiếu những ô mới nhất, và frame 10 giây ở bước 3 bù đúng phần thiếu đó.

### Vì sao gộp 100 ms

Số lần gửi chỉ phụ thuộc số người xem, không phụ thuộc mọi người tô nhanh hay chậm. Nếu một ô bị tô nhiều lần trong 100 ms, frame chỉ mang màu cuối cùng.

### Người có mạng chậm

Mỗi người xem có một hàng đợi riêng chứa 50 frame, khoảng 5 giây. Hàng đợi đầy thì node ngắt người đó. Trình duyệt tự kết nối lại và tải bức tranh mới, còn những người khác không bị chậm theo.

## Luồng 2: tô một ô

Một ô chỉ được tính là đã tô khi Kafka đã ghi. Trước lúc đó, không màn hình nào hiện nó, kể cả màn hình của người vừa bấm.

![Chín bước từ lệnh tô, qua Redis và Kafka, tới frame gửi cho mọi người xem](images/painting.png)

Bước 6 và bước 7 chạy song song, nên câu trả lời có thể tới trước hoặc sau khi ô hiện lên.

### Node kiểm tra gì trước khi ghi

Node kiểm tra theo thứ tự dưới đây và dừng ở lỗi đầu tiên:

1. Kết nối này có gửi quá nhiều tin không? Có thì ngắt.
2. Vị trí và màu có hợp lệ không? Không thì trả lời `invalid`.
3. Mã của ô đã có trong log chưa? Có rồi thì trả lời `placed` luôn, không ghi lại.
4. Nếu bật CAPTCHA: giấy phép còn hạn và đúng người không? Không thì trả lời `captcha`.
5. Hỏi Redis: người này đã chờ đủ 5 giây chưa, và IP này có tô quá nhanh không?
6. Ghi vào Kafka. Không ghi được thì trả lời `unavailable` và trả lại lượt.

Ba bước đầu chỉ dùng RAM của node. Nhờ vậy tin rác bị chặn trước khi chạm tới Redis hay Kafka.

### Hai người tô cùng một ô

Cả hai lệnh đều vào log, và Kafka xếp chúng thành một thứ tự. Mọi node đọc theo thứ tự đó, WebSocket cũng giữ đúng thứ tự frame, nên cuối cùng mọi màn hình đều hiện màu của người ghi sau.

## Luồng 3: mất kết nối và gửi lại

Trình duyệt giữ ô vừa tô cho tới khi có câu trả lời, và gửi lại trong tối đa 30 giây. Quá hạn đó, trang báo “Không tô được, hãy thử lại”.

### Phát hiện kết nối đã chết

Máy chủ treo hoặc mất điện thì kết nối không tự đóng, nên trình duyệt phải tự nhận ra:

- **Đang ngồi xem:** khi không ai tô, node vẫn gửi một frame rỗng mỗi 4 giây. Im lặng 12 giây thì trình duyệt kết nối lại.
- **Đang chờ xác nhận một ô:** trình duyệt gửi một tin rỗng mỗi giây. nginx mới không biết kết nối này nên từ chối ngay, và trình duyệt biết sớm hơn nhiều.

Mỗi lần kết nối lại chờ một khoảng ngẫu nhiên: tối đa 1 giây ở lần đầu, tăng gấp đôi sau mỗi lần hỏng, không quá 30 giây. Nhờ vậy hàng nghìn người không ùa vào cùng một lúc.

### Gửi lại mà không tô hai lần

Tô lại một ô có vẻ vô hại, nhưng có thể đè lên màu người khác vừa vẽ. Có hai lớp chặn:

1. **Lúc nhận:** node nhớ mã của mọi ô trong 60 giây gần nhất. Mã đã có trong log thì node trả lời `placed` ngay, không ghi nữa.
2. **Lúc đọc log:** nếu một ô vẫn lọt vào log hai lần, mọi node đều bỏ qua dòng thứ hai. Heatmap và phần xem lại cũng làm vậy.

Lớp thứ hai cần thiết vì khi một broker vừa chết, có thể có dòng đã ghi mà chưa node nào đọc được. Node nhận bản gửi lại sẽ tưởng ô đó chưa có.

### Trình duyệt làm gì với từng câu trả lời

| Trả lời | Ý nghĩa | Trình duyệt làm gì |
| --- | --- | --- |
| `placed` | Ô đã nằm trong log | Đếm ngược tới ô tiếp theo |
| `cooldown` | Chưa hết 5 giây | Chờ. Nếu là ô gửi lại thì tự gửi tiếp |
| `address-limit` | Mạng này tô quá nhanh | Như trên, kèm lời giải thích |
| `captcha` | Chưa chứng minh là người | Hiện CAPTCHA, giải xong thì tự gửi lại |
| `unavailable` | Redis hoặc Kafka đang có sự cố | Gửi lại sau 1-2 giây |
| `invalid` | Vị trí hoặc màu sai | Bỏ ô đó và báo lỗi |

## Chống bot, xem lại và heatmap

### Chống bot

Có bốn lớp chặn, lớp rẻ nhất đứng trước để một đợt tấn công tốn ít tài nguyên nhất.

| Lớp | Giới hạn | Kiểm tra ở đâu | Vượt quá thì |
| --- | --- | --- | --- |
| Mỗi kết nối | 20 tin liền một lúc, rồi 5 tin/giây | RAM của node | Bị ngắt |
| Số kết nối | 50 kết nối từ một IP tới một node | RAM của node | Bị ngắt |
| CAPTCHA (mặc định tắt) | Giải một lần, dùng 1 giờ | Chữ ký, node tự kiểm tra | Phải giải |
| Mỗi IP trên toàn cụm | 20 ô liền một lúc, rồi 2 ô/giây | Redis | Phải chờ |

Lớp cuối và cooldown 5 giây được kiểm tra trong cùng một script Lua. Redis chạy script liền một mạch, nên hai lệnh tô đến cùng lúc không thể cùng lọt qua. Nếu sau đó Kafka không ghi được, node trả lại lượt cho người tô.

CAPTCHA dùng Cloudflare Turnstile và chỉ hỏi khi tô ô đầu tiên. Giải xong, node cấp một giấy phép gồm giờ hết hạn và chữ ký, gắn với `uid` của người đó. Node nào cũng tự kiểm tra được chữ ký mà không cần hỏi Redis hay Cloudflare.

### Xem lại lịch sử

Log giữ mọi ô từ đầu, nên phát lại chỉ là đọc log. Log được chia thành các khúc 100.000 ô ở `/api/history/{id}/{khúc}`.

Khúc đã đầy không bao giờ đổi, nên nginx và trình duyệt giữ nó lâu dài, và thường chỉ phải đọc từ Kafka một lần. Trình duyệt tải các khúc rồi tự phát trong 20 giây.

### Heatmap

Mỗi node đếm số lần tô của từng khối 10 × 10 ô trong lúc đọc log. `/api/heatmap` chỉ trả về 10.000 con số có sẵn trong RAM, và được cache 5 giây.

## Các cách triển khai

Cùng một ứng dụng chạy được theo bốn cách, từ một node trên máy lập trình viên tới ba máy. Chỉ cấu hình Compose khác nhau, còn mã Java không đổi.

| Cách chạy | Gồm những gì | Chịu được | Địa chỉ |
| --- | --- | --- | --- |
| Phát triển | 1 node, 1 Kafka, 1 Redis | Không có dự phòng | `localhost:8080` |
| Cụm thường | 1 nginx, 2 node, 1 Kafka, 1 Redis | Mất một node | `localhost:8090` |
| Có dự phòng | 2 nginx, 2 node, 3 Kafka, 2 Redis, 3 Sentinel | Mất một tiến trình bất kỳ | `172.30.77.10` |
| Ba máy | Mỗi máy đủ mọi thứ | Mất cả một máy | Địa chỉ chung tự đặt |

![Ba máy, mỗi máy có nginx, node, Kafka, Redis và Sentinel](images/three-machines.png)

Ba máy mới chỉ được thử bằng giả lập trên một máy, chưa chạy trên ba máy thật.

### Các phần giúp cụm tự thay thế

- **Kafka** giữ ba bản của log. Một ô chỉ được tính là đã tô khi ít nhất hai broker đã có. Broker chính chết thì broker còn lại lên thay.
- **Redis** có một bản chính và các bản sao. Ba Sentinel theo dõi, và phải có hai Sentinel đồng ý mới đổi bản chính.
- **nginx** dùng chung một địa chỉ ảo do keepalived giữ. nginx đang phục vụ chết hoặc treo thì nginx khác nhận địa chỉ đó.
- **Vì sao phải cần hai máy đồng ý:** một máy bị đứt mạng dễ tưởng các máy kia đã chết và tự ý giành quyền. Máy không thấy ai khác thì phải bỏ địa chỉ chung.

### HTTPS

HTTPS mặc định tắt, và chỉ bật khi đặt `DOMAIN` trong `.env`. Khi đó service `certificate` xin chứng chỉ của Let’s Encrypt và tự gia hạn. nginx xem lại file chứng chỉ mỗi phút, nên thay chứng chỉ không cần khởi động lại và không ai bị ngắt.

Cách xin này cần tên miền thật và cổng 80 mở từ Internet. Trong mạng nội bộ, trang chạy bằng HTTP.

## Khi có thứ hỏng

Mất một phần bất kỳ thì trang tự hồi phục trong vài giây, và ô đã được xác nhận không bị mất. Điều này đúng với cụm có dự phòng và cụm ba máy.

*Mỗi sự cố đo một lần bằng `loadtest/failover.sh`; số liệu gốc ở README, giai đoạn 10, 13 và 15.*

![Gián đoạn: một node chết 1,0 giây; một broker Kafka chết 3,4; máy giữ địa chỉ chung mất điện 3,5; nginx treo 3,9; broker chính treo 8,0; Redis chính chết 8,3; mọi node khởi động lại 8,6; máy có Redis và Kafka chính mất điện 10,7; một máy bị cô lập 13,7](images/outages.png)

Trong lúc gián đoạn, ô vừa bấm vẫn được trình duyệt giữ và tự gửi lại, nên với người dùng nó chỉ hiện muộn hơn.

| Thứ bị hỏng | Hệ thống làm gì |
| --- | --- |
| Một node | Người xem của node đó tự nối sang node khác |
| Broker chính của Kafka | Broker khác lên thay; ô mới chờ tới lúc đó |
| Hai trong ba broker | Vẫn xem được, nhưng từ chối ô mới cho tới khi có lại broker thứ hai |
| Redis chính | Sentinel chọn bản sao lên thay; lúc chờ thì chỉ xem được |
| nginx đang phục vụ | nginx kia nhận địa chỉ chung; mọi người kết nối lại |
| Một máy đứt mạng | Tự bỏ địa chỉ chung; hai máy còn lại chạy tiếp |
| Hai trong ba máy | Trang tắt hẳn; bật lại một máy thì khoảng 5 giây sau chạy tiếp |
| Cả ba máy mất điện | Có điện lại thì khoảng 12 giây sau trang tự chạy |

Hai máy chết thì máy còn lại không biết mình là máy cuối cùng hay chỉ bị đứt mạng. Nếu cứ giữ địa chỉ chung, nó có thể kéo người dùng khỏi hai máy vẫn đang chạy tốt, nên nó chọn dừng.

## Theo dõi, hiệu năng và kiểm thử

### Theo dõi và cảnh báo

Prometheus lấy số liệu từ từng node mỗi 5 giây, Grafana vẽ thành dashboard, Alertmanager gộp cảnh báo rồi gửi email. Mặc định thư vào hộp thư thử Mailpit, chưa gửi ra ngoài. Phần này bật bằng `--profile monitoring`.

Hai độ trễ đáng xem nhất:

- `canvas_place_seconds`: người tô chờ câu trả lời bao lâu.
- `canvas_log_delay_seconds`: từ lúc tô tới lúc một node đọc được ô đó.

| Nhóm cảnh báo | Tên | Báo khi |
| --- | --- | --- |
| Người dùng nhận ra | `PaintingFails`, `PaintingIsSlow`, `CaptchaUnavailable` | Không tô được, tô chậm, không kiểm tra được CAPTCHA |
| Đang mất dự phòng | `NodeMissing`, `NginxDown`, `RedisDown`, `NotExactlyOneRedisPrimary`, `LogNotFullyReplicated` | Một phần của cụm đã hỏng, lần hỏng sau có thể làm sập trang |
| Khác | `CertificateExpires`, `AlertsNotDelivered` | Chứng chỉ sắp hết hạn, email không gửi được |

### Hiệu năng với 10.000 người xem

Mục tiêu là p99 dưới 300 ms, và cả hai cách đều đạt. Đo trên cụm hai node với 50 ô/giây, không ai thiếu ô nào.

| Giao thức | p99 | CPU nginx | RAM nginx |
| --- | --- | --- | --- |
| HTTP | 183-185 ms | 192-197% | 315 MB |
| HTTPS | 195-210 ms | 227-235% | 658 MB |

CPU 100% là một luồng, và máy đo có 8 luồng. nginx là phần tốn CPU nhất, vì mọi frame gửi cho mọi người đều đi qua nó. Công cụ đo chạy chung máy với cụm, và người xem giả không tải bức tranh ban đầu.

### Kiểm thử

Mỗi lần push lên `main`, GitHub Actions chạy bốn việc song song:

- **test:** 61 test Java, với Redis và Kafka thật trong container.
- **config:** kiểm tra file Compose, cảnh báo, dashboard và script.
- **cluster:** dựng cụm có dự phòng, giết Redis, một broker, nginx, rồi khởi động lại mọi node. Đạt khi không mất ô nào và có email báo.
- **machines:** dựng ba máy giả lập, tắt điện một máy, cô lập một máy, rồi xin chứng chỉ thử.

Thử sự cố trên máy mình bằng `loadtest/failover.sh`, đo nhiều người xem bằng `loadtest/crowd.sh`. Cách chạy nằm trong [README](../README.md).

## Đọc mã nguồn từ đâu

Nên bắt đầu với ba file `CanvasWebSocketHandler`, `CanvasReplica` và `PixelBroadcaster`: nhận ô, đọc log, gửi cho người xem. Mã Java nằm trong `src/main/java/dev/pixelcanvas`.

| Muốn hiểu | Xem file |
| --- | --- |
| Nhận và kiểm tra lệnh tô | [`ws/CanvasWebSocketHandler.java`](../src/main/java/dev/pixelcanvas/ws/CanvasWebSocketHandler.java) |
| Ghi ô vào Kafka | [`canvas/PixelPublisher.java`](../src/main/java/dev/pixelcanvas/canvas/PixelPublisher.java) |
| Đọc log, giữ bức tranh, khởi động | [`canvas/CanvasReplica.java`](../src/main/java/dev/pixelcanvas/canvas/CanvasReplica.java) |
| Nhớ mã các ô gần đây | [`canvas/RecentIds.java`](../src/main/java/dev/pixelcanvas/canvas/RecentIds.java) |
| Gộp ô và gửi cho mọi người | [`ws/PixelBroadcaster.java`](../src/main/java/dev/pixelcanvas/ws/PixelBroadcaster.java) |
| Hàng đợi của từng người xem | [`ws/CanvasClient.java`](../src/main/java/dev/pixelcanvas/ws/CanvasClient.java) |
| Cooldown và giới hạn theo IP | [`limit/PaintLimiter.java`](../src/main/java/dev/pixelcanvas/limit/PaintLimiter.java), [`resources/redis/paint-limit.lua`](../src/main/resources/redis/paint-limit.lua) |
| CAPTCHA và giấy phép | [`captcha/CaptchaVerifier.java`](../src/main/java/dev/pixelcanvas/captcha/CaptchaVerifier.java), [`captcha/HumanPass.java`](../src/main/java/dev/pixelcanvas/captcha/HumanPass.java) |
| Xem lại lịch sử | [`canvas/History.java`](../src/main/java/dev/pixelcanvas/canvas/History.java) |
| Trình duyệt: kết nối, tô, gửi lại | [`resources/static/app.js`](../src/main/resources/static/app.js) |
| Trình duyệt: vạch kẻ, thước, bản đồ thu nhỏ | [`resources/static/grid.js`](../src/main/resources/static/grid.js) |
| Mọi thông số chỉnh được | [`resources/application.yml`](../src/main/resources/application.yml) |
| Cache, chia tải, HTTPS | [`nginx.conf`](../nginx.conf) |
| Các cách triển khai | [`compose.yml`](../compose.yml), [`compose.ha.yml`](../compose.ha.yml), [`compose.machine.yml`](../compose.machine.yml) |
| Cảnh báo | [`monitoring/alerts.yml`](../monitoring/alerts.yml) |

## Giới hạn đã biết

- **Kafka và Redis không có mật khẩu.** Ai vào được cổng của chúng là sửa được bức tranh, nên phải có tường lửa.
- **Nhiều người chung một IP dùng chung giới hạn 2 ô/giây.** Trong mạng nội bộ có thể gặp điều này. Tắt bằng `CANVAS_LIMITS_PERIP=false`, nhưng chặn bot sẽ yếu đi.
- **`uid` do trình duyệt tự sinh,** nên xóa dữ liệu trang là thành người mới. Chỉ CAPTCHA và giới hạn theo IP mới cản được việc này.
- **Log chỉ lớn lên,** khoảng 42 byte mỗi ô khi đo ở 500 ô/giây. Xem lại phải tải toàn bộ lịch sử, khoảng 35 MB cho 5 triệu ô.
- **Xóa topic Kafka** thì phải khởi động lại mọi node.
- **Cả ba máy mất điện cùng lúc** có thể làm mất vài giây cuối, vì Kafka trả lời khi ô mới nằm trong RAM của hai máy.
- **Chưa thử:** ba máy thật, tên miền thật với Let’s Encrypt, khóa CAPTCHA thật, và người xem qua mạng chậm.
