---
title: Hướng dẫn viết devblog
description: Quy tắc viết cho series "Votee từ bên trong" trong website/blog. Tệp này bị loại khỏi build (tên bắt đầu bằng "_").
---

<!--
Dành cho người viết. Thuật ngữ, quy tắc diagram và quy ước kỹ thuật dùng chung với docs:
website/docs/_style-guide.md (mục 3, 4, 6). Nhân vật và bối cảnh: _running-example.md.
Rationale chưa có bài nào phủ, chờ viết: _rationale-backlog.md.
-->

## 0. Blog khác docs ở đâu

Docs là **technical reference**: chỉ mô tả hệ thống làm gì, contract, invariant, cấu hình, failure mode và vị trí code, không có lý do thiết kế. Blog là **nơi duy nhất giải thích vì sao**: một mạch kể đi qua nhiều module để trả lời một câu hỏi lớn, nêu bài toán, phương án ngây thơ, phương án đã xét, lựa chọn và đánh đổi, rồi trỏ sang docs khi người đọc cần tra chi tiết.

Người đọc: biết lập trình, web API, SQL cơ bản; chưa biết distributed systems và chưa biết Votee. Series đọc từ bài 1.1 trở đi; một bài không dùng khái niệm mà bài trước chưa giải thích, trừ khi đặt hộp Khái niệm.

Vì docs không còn rationale, bài blog không viện dẫn docs làm nguồn của một lý do ("docs nêu lý do…"). Lý do được viết thẳng trong bài, với nguồn là code, lịch sử git hoặc chủ hệ thống.

## 1. Giọng văn

Series là tài liệu engineering, không phải văn kể chuyện.

- Xưng **"chúng ta"** như một nhóm kỹ sư đi qua bài toán. Câu ngắn, một ý một câu.
- Không dựng cảnh, không ẩn dụ, không câu cảm thán, không câu kết "đắt". Mở bài bằng bài toán kỹ thuật, không bằng một khung giờ hay một tình huống kịch tính.
- Tựa bài mô tả thẳng nội dung kỹ thuật: tên kỹ thuật hoặc thành phần, kèm phạm vi. Ví dụ: "Transactional outbox và outbox relay", không phải "Sự kiện không được phép thất lạc".
- Một bài một khái niệm chính. Khái niệm phải được giải thích (trong bài này hoặc bài trước đó) trước khi được dùng.
- Không xưng hô trực tiếp với người đọc và không dùng các từ giọng hội thoại mà `npm run check-tone` cấm (danh sách ở `website/scripts/check-tone.mjs`). Script này quét cả `website/blog`.
- Văn xuôi cho lý do; bảng cho dữ kiện tra cứu và so sánh; code và config thật cho cơ chế.
- Thuật ngữ theo mục 6 của `website/docs/_style-guide.md` (giữ `vote`, `campaign`, `quota`, `ledger`… bằng tiếng Anh).

## 2. Cấu trúc một bài

1. **Front matter:** `slug`, `title` (`"P.N — <tựa>"`, xem mục 4), `description` (một câu nêu bài trả lời gì), `authors: [viethung]`, `tags` (luôn có `series` và tag của phần `phan-P`, cộng tag chủ đề trong `tags.yml`), `date` (mục 4).
2. **Mở bài (trước `{/* truncate */}`):** một đoạn nêu bài toán kỹ thuật và điều bài trả lời. Tối đa hai đoạn, không dựng cảnh.
3. **Thân bài** theo mạch: bài toán → cách đơn giản nhất → nó hỏng ở đâu (ví dụ cụ thể) → cách Votee làm (code, config, sơ đồ) → cái giá → nếu bỏ cơ chế này thì. Không bắt buộc đủ, nhưng luôn có bài toán, cơ chế và cái giá.
4. **Tóm tắt & từ khoá:** vài câu điều cần nhớ, bảng từ khoá ngắn.
5. **Đọc sâu trong docs:** liên kết tới trang docs tương ứng (đường dẫn tuyệt đối `/docs/...`).
6. **Bài tiếp theo:** một câu nối sang bài sau, liên kết bằng tựa.

Độ dài mục tiêu: 1.000 đến 1.800 từ. Dài hơn thì tách bài.

## 3. Quy tắc nội dung

- **Lý do phải có nguồn** (code, lịch sử git, `docs/*.md` ở gốc repo, chủ hệ thống). Lý do tự suy ra ghi "Suy luận từ code:" và liệt kê khi báo cáo. Không bịa lý do để câu chuyện mượt hơn.
- **Hộp Khái niệm** `:::info[Khái niệm: …]` ở lần đầu khái niệm xuất hiện trong series (theo thứ tự bài), tối đa 6 dòng: định nghĩa ngắn, một ví dụ kỹ thuật, dùng ở đâu trong Votee. Bài sau liên kết về bài đã giải thích hoặc [Glossary](/docs/review/glossary).
- **Mổ xẻ một quyết định:** chọn các góc nhìn hợp với nội dung: vấn đề và cách ngây thơ, phương án đã xét và vì sao không chọn, lựa chọn và vì sao hợp, đánh đổi, nơi pattern được dùng lại, điều rút ra. Bảng chỉ chứa dữ kiện so sánh; lý do viết thành văn xuôi.
- **Diagram:** ưu tiên dùng lại SVG trong `website/static/img/diagrams/`. Mermaid cho sequence/flow đơn giản viết riêng cho blog. Sơ đồ phức tạp vẽ bằng `archify`, nguồn ở `website/diagrams/`. Chữ trong diagram bằng tiếng Anh; chú thích `Hình N.`, alt text và đoạn **Cách đọc** bằng tiếng Việt.
- **Code và số liệu:** trích nguyên văn từ code hiện tại, phần lược đánh dấu `// ...`, có `title=` là đường dẫn từ gốc repo. Số đo lấy từ `docs/performance.md` kèm ngữ cảnh đo (laptop, tương đối). Số minh hoạ ghi rõ là ví dụ.
- **Viết về thiết kế hiện tại, không kể lịch sử thay đổi.** Bài nói hệ thống hiện được gì và đánh đổi gì. Không kể "trước đây làm X, gặp lỗi, đổi sang Y", không trích commit để kể chuyện sửa lỗi. Phương án ngây thơ và phương án đã xét chỉ dùng để so với thiết kế hiện tại. Một sự cố hay kết quả chaos test chỉ nhắc như bằng chứng cho một invariant đang đúng, gói trong một câu.
- **Không nhắc ADR.**
- **Backlog:** khi viết bài mới hoặc mở rộng bài cũ, xem `_rationale-backlog.md` và xoá các mục đã được phủ.

## 4. Outline series và đánh số

Series chia thành bảy phần. Mỗi phần là một thư mục trong `website/blog`; số bài đánh **trong phần**, nên thêm hoặc bớt một bài chỉ đánh số lại các bài cùng phần.

Sidebar của blog nhóm bài theo tag `phan-P` của bài và dùng `label` của tag đó trong `tags.yml` làm tiêu đề nhóm (plugin `website/plugins/blog-series-parts.ts`). Bài thiếu tag `phan-P` vẫn hiện theo thứ tự `date` nhưng không có tiêu đề nhóm.

| Thành phần | Quy ước |
|---|---|
| Thư mục | `PP-<tên-phần>/`, ví dụ `02-nen-tang/` |
| Tên file | `NN-<slug>.mdx`, `NN` là số bài trong phần |
| `title` | `"P.N — <tựa>"`, ví dụ `"2.4 — Kafka cơ bản: topic, partition, consumer group, offset"` |
| `date` | `2026-12-07TPP:MM` với `PP` là số phần, `MM` = `N × 5`. Phút cách nhau 5 nên chèn bài mới vào giữa không phải đổi `date` của bài khác |
| `slug` | Không bao giờ đổi. Khi tách bài, phần đầu giữ slug cũ, phần tách ra dùng slug mới |
| Liên kết chéo | Bằng **tựa ngắn** trong bảng dưới, không bằng số: `[Transactional outbox](/blog/su-kien-khong-that-lac)`, `bài [Kafka cơ bản](/blog/kafka-co-ban)`. Docs liên kết blog theo cùng quy ước |

Chèn một bài: tạo file trong thư mục phần với `date` nằm giữa hai bài kề (ví dụ `03:17` giữa `03:15` và `03:20`), đổi `NN` trong tên file và số `N` trong `title` của các bài sau nó **trong phần đó**, thêm một dòng vào bảng dưới. Không phải sửa liên kết và `date` của bài khác.

| # | Slug | Tựa | Tựa ngắn (dùng làm chữ liên kết) |
|---|---|---|---|
| | | **Phần 1 · Giới thiệu** (`01-gioi-thieu`, `phan-1`) | |
| 1.1 | `votee-la-gi` | Votee: yêu cầu nghiệp vụ và phạm vi | Yêu cầu nghiệp vụ |
| 1.2 | `kien-truc-tong-quan` | Kiến trúc tổng quan: thành phần và luồng chính | Kiến trúc tổng quan |
| 1.3 | `mot-nut-vote` | Yêu cầu phi chức năng: retry, concurrency, lỗi từng phần, thời gian | Yêu cầu phi chức năng |
| | | **Phần 2 · Nền tảng engineering** (`02-nen-tang`, `phan-2`) | |
| 2.1 | `chia-he-thong-o-dau` | Microservices: bounded context và database-per-service | Bounded context và database-per-service |
| 2.2 | `giao-tiep-giua-service` | Giao tiếp giữa service: HTTP đồng bộ và event bất đồng bộ | HTTP và event giữa các service |
| 2.3 | `api-gateway-envoy` | API gateway với Envoy: routing, rate limit, timeout, retry | API gateway với Envoy |
| 2.4 | `kafka-co-ban` | Kafka cơ bản: topic, partition, consumer group, offset | Kafka cơ bản |
| 2.5 | `postgresql-transaction-lock` | PostgreSQL: transaction, isolation level, lock và connection pool | Transaction và lock trong PostgreSQL |
| 2.6 | `hexagonal-architecture` | Hexagonal architecture: cấu trúc bên trong một service | Hexagonal architecture |
| 2.7 | `test-kien-truc-va-contract` | Test kiến trúc và contract giữa các service | Test kiến trúc và contract |
| 2.8 | `tai-va-bottleneck` | Tải, latency và bottleneck: đọc số đo của Votee | Tải và bottleneck |
| | | **Phần 3 · Ghi vote** (`03-ghi-vote`, `phan-3`) | |
| 3.1 | `trong-tai-duy-nhat` | Transaction ghi vote: PostgreSQL là source of truth | Transaction ghi vote |
| 3.2 | `quota-duoi-concurrency` | Quota dưới concurrency: conditional upsert, savepoint, lock ordering | Quota dưới concurrency |
| 3.3 | `bam-hai-lan-tinh-mot-lan` | Idempotency key cho API vote | Idempotency |
| 3.4 | `idempotent-consumer` | Idempotent consumer: chặn trùng theo danh tính của sự thật | Idempotent consumer |
| 3.5 | `de-database-giu-luat` | Data modeling: constraint, trigger insert-only và kiểu dữ liệu | Data modeling |
| 3.6 | `index-khoa-ngoai-migration` | Partial index, foreign key và migration | Index và migration |
| | | **Phần 4 · Messaging** (`04-messaging`, `phan-4`) | |
| 4.1 | `kafka-topic-partition` | Topic, partition key và thứ tự event trong Votee | Partition key và thứ tự event |
| 4.2 | `su-kien-khong-that-lac` | Transactional outbox và outbox relay | Transactional outbox |
| 4.3 | `kafka-consumer-retry-dlq` | Kafka consumer: at-least-once, retry và DLQ | Kafka consumer và DLQ |
| 4.4 | `dong-bo-campaign-bang-event` | Đồng bộ campaign bằng event có version | Đồng bộ campaign bằng event |
| | | **Phần 5 · Danh tính và thanh toán** (`05-danh-tinh-va-thanh-toan`, `phan-5`) | |
| 5.1 | `cong-vao-va-danh-tinh` | Xác thực: JWT RS256, JWKS và xoay khoá | JWT và JWKS |
| 5.2 | `thanh-toan-nhieu-provider` | Payment: ports & adapters cho nhiều provider | Payment nhiều provider |
| 5.3 | `webhook-refund-chargeback` | Webhook thanh toán, refund và chargeback | Webhook thanh toán |
| 5.4 | `saga-hai-database` | Saga cho paid vote: reserve, capture, release | Saga cho paid vote |
| 5.5 | `resolution-thay-cho-ttl` | Resolution thay cho TTL: reservation mồ côi trong saga | Resolution thay cho TTL |
| 5.6 | `bulkhead-circuit-breaker` | Bulkhead và circuit breaker cho lời gọi đồng bộ | Bulkhead và circuit breaker |
| | | **Phần 6 · Kết quả và chống gian lận** (`06-ket-qua-va-chong-gian-lan`, `phan-6`) | |
| 6.1 | `ranking-khong-lui` | Live ranking: CQRS và projector theo batch | Live ranking và CQRS |
| 6.2 | `ranking-cache-va-dong-bang` | Cache ranking trong Redis, rebuild và đóng băng | Cache ranking và đóng băng |
| 6.3 | `thoi-gian-la-dependency` | Campaign state machine, database clock và closing barrier | Database clock và closing barrier |
| 6.4 | `finalization-va-versioned-result` | Finalization handshake và versioned result | Finalization và versioned result |
| 6.5 | `fan-club-hay-vote-farm` | Chống gian lận: danh tính, rate limit và proof of work | Chống gian lận |
| 6.6 | `integrity-review` | Integrity review và certification | Integrity review |
| | | **Phần 7 · Vận hành và tổng kết** (`07-van-hanh-va-tong-ket`, `phan-7`) | |
| 7.1 | `kiem-thu-tren-ha-tang-that` | Kiểm thử trên PostgreSQL, Kafka và Redis thật | Kiểm thử trên hạ tầng thật |
| 7.2 | `tu-laptop-len-aws` | Triển khai: từ Docker Compose lên AWS | Từ Docker Compose lên AWS |
| 7.3 | `eks-va-chaos-test` | EKS: IRSA, NetworkPolicy, chịu mất pod và chaos test | EKS và chaos test |
| 7.4 | `ky-thuat-dang-chu-y` | Các kỹ thuật đáng chú ý trong Votee | Kỹ thuật đáng chú ý |
| 7.5 | `ban-do-design-pattern` | Danh mục design pattern trong Votee | Danh mục design pattern |
| 7.6 | `nhin-lai` | Giới hạn hiện tại và hướng scale | Giới hạn và hướng scale |

## 5. Kiểm tra trước khi báo hoàn thành

`npm run build`, `npm run check-tone`, `npm run check-paths` trong `website`; mở `/blog` xem thứ tự bài; liệt kê các lý do "suy luận từ code" để chủ hệ thống xác nhận.
