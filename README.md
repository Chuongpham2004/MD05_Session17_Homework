# MD05 Session 17 – EFK/ELK Stack

## Bài tập 1: Khởi tạo EFK/ELK Stack với Docker Compose
### Lỗi ban đầu
Kibana báo `Elasticsearch is unreachable` / `Kibana server is not ready yet` vì cấu hình:

```yaml
- ELASTICSEARCH_HOSTS=http://elasticsearch:9300
```

Elasticsearch có 2 port:

| Port | Mục đích |
|------|----------|
| **9200** | HTTP REST API – client (Kibana, Fluentd, Logstash, curl...) gọi vào đây |
| **9300** | Transport – giao tiếp nội bộ giữa các node trong cluster (binary protocol, không phải HTTP) |

Kibana gửi request HTTP vào port 9300 nên không nhận được phản hồi hợp lệ.

### Cách sửa
Trong `docker-compose.yml`, đổi về đúng port HTTP:

```yaml
- ELASTICSEARCH_HOSTS=http://elasticsearch:9200
```

Ngoài ra bổ sung:
- `ports` để truy cập từ máy host (9200, 5601).
- `ES_JAVA_OPTS=-Xms512m -Xmx512m` giới hạn RAM cho Elasticsearch.
- `healthcheck` cho Elasticsearch + `depends_on: condition: service_healthy` để Kibana chỉ khởi động khi ES đã sẵn sàng.
- Volume `es-data` để giữ dữ liệu khi restart container.

### Chạy
```bash
docker compose up -d
```

### Kiểm tra
```bash
curl http://localhost:9200              # thông tin cluster ES 7.17.0
curl http://localhost:5601/api/status   # overall.state = "green"
```

Mở trình duyệt: http://localhost:5601 → giao diện Kibana hiển thị bình thường, không còn lỗi `server is not ready yet`.

Dừng hệ thống:
```bash
docker compose down        # giữ dữ liệu
docker compose down -v     # xoá luôn volume
```

---

## Bài tập 2: Cấu hình Logstash nhận log từ Spring Boot

### Lỗi ban đầu
Logback gửi log qua TCP tới cổng 5000, **mỗi event là 1 dòng JSON** (kết thúc bằng `\n`), nhưng input `tcp` không khai báo `codec` nên dùng mặc định `plain`. Logstash coi cả dòng là chuỗi thô, nhét vào field `message`, nên không lọc được theo `level`, `traceId`...

![Trước khi sửa](docs/images/bai2-truoc-khi-sua.png)

### Cách sửa – `logstash/pipeline/logstash.conf`
```conf
input {
  tcp {
    port => 5000
    codec => json_lines   # tách theo \n và parse từng dòng thành JSON
  }
}
output {
  elasticsearch {
    hosts => ["http://elasticsearch:9200"]
  }
  stdout { codec => rubydebug }
}
```
Dùng `json_lines` thay vì `json` vì TCP là luồng liên tục, cần tách message theo ký tự xuống dòng.

Sau khi sửa, Logstash tách được các field riêng `level`, `traceId`, `message`:

![Sau khi sửa](docs/images/bai2-sau-khi-sua.png)

### Spring Boot gửi log tới Logstash
- `build.gradle`: thêm `spring-boot-starter-web` và `net.logstash.logback:logstash-logback-encoder:8.1`.
- `src/main/resources/logback-spring.xml`: appender `LogstashTcpSocketAppender` gửi tới `localhost:5000` với `LogstashEncoder` (JSON 1 dòng/event). *(Bài 3 đổi field `app=storex` thành `app_name`.)*
- `HelloController` (`GET /hello`): ghi 1 log INFO và 1 log ERROR để test.

### Chạy & kiểm tra
```bash
docker compose up -d                  # elasticsearch, kibana, logstash
./gradlew bootRun                     # chạy app ở cổng 8080
curl http://localhost:8080/hello      # sinh log
curl "http://localhost:9200/_cat/indices/logstash-*?v"
```
Document trong Elasticsearch có cấu trúc (không còn là chuỗi thô):
```json
{
  "message": "Loi gia lap de test Logstash",
  "level": "ERROR",
  "level_value": 40000,
  "logger_name": "org.example.md05_session17_homework.controller.HelloController",
  "thread_name": "http-nio-8080-exec-4",
  "app": "storex",
  "@timestamp": "2026-12-11T04:56:28.873Z"
}
```
Trong Kibana: **Stack Management → Index Patterns** tạo `logstash-*` (time field `@timestamp`), vào **Discover** và lọc bằng KQL `app : "storex" and level : "ERROR"`.

---

## Bài tập 3: Phân loại Log theo Index trên Elasticsearch

### Vấn đề
Output Elasticsearch dùng index cố định nên log của `user-service` và `order-service` bị dồn chung vào một index `logstash-*`, khó tách quyền, retention hay tìm kiếm theo service.

### Cách sửa
**1. Spring Boot gửi kèm `app_name`** – `src/main/resources/logback-spring.xml`:
```xml
<springProperty scope="local" name="APP_NAME" source="spring.application.name" defaultValue="unknown-service"/>
...
<encoder class="net.logstash.logback.encoder.LogstashEncoder">
    <customFields>{"app_name":"${APP_NAME}"}</customFields>
</encoder>
```
Mỗi service chỉ cần đặt `spring.application.name` (vd `user-service`, `order-service`).

**2. Logstash dùng index động** – `logstash/pipeline/logstash.conf`:
```conf
filter {
  if ![app_name] {
    mutate { add_field => { "app_name" => "unknown-service" } }
  }
  mutate { lowercase => [ "app_name" ] }   # tên index ES bắt buộc chữ thường
}
output {
  elasticsearch {
    hosts => ["http://elasticsearch:9200"]
    index => "%{[app_name]}-%{+YYYY.MM.dd}"
  }
}
```
- `%{[app_name]}` lấy giá trị field `app_name` của từng event, `%{+YYYY.MM.dd}` lấy ngày từ `@timestamp`.
- Filter đảm bảo log thiếu `app_name` không tạo ra index tên `%{[app_name]}-...`, và tên có chữ hoa (vd `MD05_Session17_Homework`) không làm ES từ chối index.

### Chạy & kiểm tra
Giả lập 2 service bằng cùng một jar với tên khác nhau:
```bash
docker compose up -d
./gradlew bootJar
java -jar build/libs/MD05_Session17_Homework-0.0.1-SNAPSHOT.jar --server.port=8081 --spring.application.name=user-service
java -jar build/libs/MD05_Session17_Homework-0.0.1-SNAPSHOT.jar --server.port=8082 --spring.application.name=order-service
curl http://localhost:8081/hello
curl http://localhost:8082/hello
curl "http://localhost:9200/_cat/indices?v&s=index"
```
Kết quả (`GET _cat/indices`):
```
health status index                     pri rep docs.count
yellow open   order-service-2026.12.12    1   1         13
yellow open   user-service-2026.12.12     1   1         13
```
Kiểm tra trên Kibana Dev Tools – `GET _cat/indices?v`:

![Kết quả _cat/indices](docs/images/bai3-cat-indices.png)

Trong Kibana tạo index pattern `user-service-*` và `order-service-*` (hoặc `*-service-*` để xem chung).

---

## Bài tập 4: Phân tích và sửa lỗi Lost Log khi Logstash nghẽn

### Phân tích: vì sao appender TCP đồng bộ làm chậm ứng dụng chính?
Với appender đồng bộ, lệnh `log.info(...)` chạy ngay trên **thread đang xử lý request**:

```
Request thread ──► log.info() ──► encode JSON ──► socket.write() ──► Logstash
                                                     ▲
                                  Logstash chậm → TCP buffer đầy → write() BLOCK
```
1. Logstash xử lý không kịp 10.000 log/s, buffer nhận của nó và TCP send buffer phía app lần lượt đầy.
2. `socket.write()` phải chờ Logstash đọc bớt dữ liệu, nên thread request bị treo theo.
3. Tomcat chỉ có khoảng 200 thread. Khi các thread đều kẹt ở bước ghi log thì request mới phải xếp hàng, client gặp **Timeout**, và hệ thống chính bị gián đoạn chỉ vì **hệ thống log** chậm.
4. Nếu Logstash chết hẳn, mỗi lần gọi log còn phải chờ connect/write timeout, nên app càng chậm hơn.

Ghi log là việc phụ, không được phép làm chậm hoặc làm sập việc chính là xử lý đơn hàng.

### Cách sửa: bọc appender TCP trong `AsyncAppender`
`src/main/resources/logback-spring.xml`:
```xml
<appender name="LOGSTASH" class="net.logstash.logback.appender.LogstashTcpSocketAppender">
    <destination>${LOGSTASH_HOST:-localhost}:5000</destination>
    <connectionTimeout>5 seconds</connectionTimeout>
    <writeTimeout>10 seconds</writeTimeout>
    <reconnectionDelay>2 seconds</reconnectionDelay>
    <keepAliveDuration>5 minutes</keepAliveDuration>
    <encoder class="net.logstash.logback.encoder.LogstashEncoder">
        <customFields>{"app_name":"${APP_NAME}"}</customFields>
    </encoder>
</appender>

<appender name="ASYNC_LOGSTASH" class="ch.qos.logback.classic.AsyncAppender">
    <queueSize>10000</queueSize>
    <discardingThreshold>2000</discardingThreshold>
    <neverBlock>true</neverBlock>
    <includeCallerData>false</includeCallerData>
    <maxFlushTime>5000</maxFlushTime>
    <appender-ref ref="LOGSTASH"/>
</appender>

<root level="INFO">
    <appender-ref ref="CONSOLE"/>
    <appender-ref ref="ASYNC_LOGSTASH"/>   <!-- trỏ vào bản async, không trỏ thẳng LOGSTASH -->
</root>
```

```
Request thread ──► log.info() ──► queue.offer() ──► trả về ngay (vài µs)
                                      │
                    AsyncAppender worker thread ──► LogstashTcpSocketAppender ──► Logstash
```

| Tham số | Giá trị | Ý nghĩa |
|---|---|---|
| `queueSize` | 10000 | Hàng đợi trong RAM, đệm được khoảng 1 giây log lúc cao điểm Sale |
| `discardingThreshold` | 2000 | Khi hàng đợi chỉ còn dưới 2.000 chỗ trống thì bỏ TRACE/DEBUG/INFO và **vẫn giữ WARN/ERROR** |
| `neverBlock` | true | Hàng đợi đầy thì bỏ log chứ **không block** thread request (mặc định `false` sẽ chờ) |
| `includeCallerData` | false | Không lấy tên file và số dòng của lời gọi log, vì việc này phải dựng stack trace, tốn CPU |
| `maxFlushTime` | 5000 | Khi tắt app, chờ tối đa 5 giây để đẩy nốt log còn trong hàng đợi |
| `connectionTimeout` / `writeTimeout` | 5s / 10s | Worker thread không bị treo vô hạn khi Logstash không phản hồi |

**Đánh đổi:** `neverBlock=true` ưu tiên app chạy ổn định hơn là giữ đủ 100% log. Nếu bắt buộc không được mất log nào (ví dụ log audit), cần thêm một lớp đệm bền vững như **Kafka/Redis** giữa app và Logstash, hoặc bật **Persistent Queue** của Logstash (`queue.type: persisted`) để chịu được lúc Logstash restart.

> Ghi chú: bản thân `LogstashTcpSocketAppender` cũng có sẵn một ring buffer bất đồng bộ (8192 event). `AsyncAppender` thêm một lớp hàng đợi chuẩn của Logback có thể cấu hình rõ ràng: kích thước, ưu tiên giữ WARN/ERROR, chính sách khi đầy, flush lúc shutdown.

### Kiểm tra
Endpoint `GET /load?n=10000` ghi liền 10.000 dòng log để giả lập đợt Sale, rồi trả về thời gian thread request bị chiếm. Log này đi qua logger `storex.load` và chỉ gửi sang Logstash, không in ra console.

```bash
docker compose up -d
./gradlew bootJar
java -jar build/libs/MD05_Session17_Homework-0.0.1-SNAPSHOT.jar --server.port=8083 --spring.application.name=storex

curl "localhost:8083/load?n=10000"        # Logstash bình thường

docker pause logstash                     # giả lập Logstash nghẽn hoàn toàn
curl "localhost:8083/load?n=10000"
curl localhost:8083/hello                 # app vẫn phản hồi bình thường
docker unpause logstash

curl "localhost:9200/storex-*/_count?q=message:Sale"
```

Kết quả đo được:

| Tình huống | Thời gian ghi 10.000 log | HTTP |
|---|---|---|
| Logstash bình thường | 36 ms | 200 |
| Logstash bị `pause` (lần 1/2/3) | 10 ms / 12 ms / 8 ms | 200 |
| `/hello` khi Logstash bị `pause` | 4 ms | 200 |

Kể cả khi Logstash đứng hẳn, request vẫn trả về trong vài ms, **thread xử lý chính không bị block**. Sau khi `unpause`, Elasticsearch nhận được **38.154 / 40.000** log. Phần đã vào hàng đợi được đẩy tiếp lên Logstash, còn khoảng 1.846 log INFO bị bỏ có chủ đích lúc hàng đợi đầy, đúng theo cấu hình `neverBlock` và `discardingThreshold`.

#### Kết quả test lại (ảnh chụp)
Terminal: sau `docker pause logstash`, `/load` (10.000 log) và `/hello` vẫn trả **HTTP 200 trong khoảng 2–7 ms**:

![Test khi pause Logstash](docs/images/bai4-pause-logstash.png)

Sau `docker unpause logstash`, Kibana Dev Tools `GET storex-*/_count`:

![Đếm log trên Kibana](docs/images/bai4-kibana-count.png)

| Bước | Log ghi ra | Log vào ES (`message:Sale`) |
|---|---|---|
| Logstash bình thường | 10.000 | 9.955 |
| + 2 lần `/load` khi Logstash bị pause | 30.000 | 29.909 (99,7%) |

`_count` trên Kibana ra 29.922 vì có thêm vài log khác của app, ví dụ log khởi động và log `/hello`.

**Vì sao lúc Logstash bình thường vẫn thiếu 45 log?** 10.000 log được ghi dồn trong khoảng 34 ms, nhanh hơn tốc độ worker thread kịp lấy ra. Hàng đợi chạm ngưỡng `discardingThreshold` (chỉ còn dưới 2.000 chỗ trống), nên một ít log INFO bị bỏ để dành chỗ cho WARN/ERROR. Đây đúng là cơ chế "xả van" đã cấu hình. Nếu cần giữ đủ hơn khi traffic dồn đột ngột thì tăng `queueSize`, hoặc đặt `discardingThreshold=0`; khi đó log chỉ bị bỏ lúc hàng đợi đã đầy hẳn.
