# MD05 Session 17 – Bài tập 1: Khởi tạo EFK/ELK Stack với Docker Compose

## Lỗi ban đầu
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

## Cách sửa
Trong `docker-compose.yml`, đổi về đúng port HTTP:

```yaml
- ELASTICSEARCH_HOSTS=http://elasticsearch:9200
```

Ngoài ra bổ sung:
- `ports` để truy cập từ máy host (9200, 5601).
- `ES_JAVA_OPTS=-Xms512m -Xmx512m` giới hạn RAM cho Elasticsearch.
- `healthcheck` cho Elasticsearch + `depends_on: condition: service_healthy` để Kibana chỉ khởi động khi ES đã sẵn sàng.
- Volume `es-data` để giữ dữ liệu khi restart container.

## Chạy
```bash
docker compose up -d
```

## Kiểm tra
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
