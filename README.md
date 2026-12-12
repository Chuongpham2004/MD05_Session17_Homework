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
