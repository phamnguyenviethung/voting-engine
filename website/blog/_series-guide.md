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

Người đọc: biết lập trình, web API, SQL cơ bản; chưa biết distributed systems và chưa biết Votee. Series đọc từ bài 0 trở đi; một bài không dùng khái niệm mà bài trước chưa giải thích, trừ khi đặt hộp Khái niệm.

Vì docs không còn rationale, bài blog không viện dẫn docs làm nguồn của một lý do ("docs nêu lý do…"). Lý do được viết thẳng trong bài, với nguồn là code, lịch sử git hoặc chủ hệ thống.

## 1. Giọng văn

- Kể chuyện, xưng **"chúng ta"** như một nhóm kỹ sư cùng đi qua bài toán: "Chúng ta thử cách đơn giản nhất trước."
- Không xưng hô trực tiếp với người đọc và không dùng các từ giọng hội thoại mà `npm run check-tone` cấm (danh sách ở `website/scripts/check-tone.mjs`). Script này quét cả `website/blog`.
- Văn xuôi là chính. Bảng chỉ dùng để tra cứu hoặc so sánh dữ kiện; lý do luôn viết thành câu.
- Thuật ngữ theo mục 6 của `website/docs/_style-guide.md` (giữ `vote`, `campaign`, `quota`, `ledger`… bằng tiếng Anh).

## 2. Cấu trúc một bài

1. **Front matter:** `slug`, `title` ("Bài N — …"), `description`, `authors: [viethung]`, `tags` (chỉ dùng tag có trong `tags.yml`), `date` tăng dần theo thứ tự bài để `sortPosts: 'ascending'` xếp đúng.
2. **Mở bài (trước `{/* truncate */}`):** một cảnh ngắn với An / Chi / Dũng và câu hỏi lớn của bài. Tối đa hai đoạn.
3. **Thân bài** theo mạch: bài toán → cách ngây thơ → nó vỡ ở đâu (cụ thể, có ví dụ) → giải pháp của Votee → cái giá → "nếu bỏ cơ chế này thì". Không bắt buộc đủ, nhưng luôn có bài toán, giải pháp và cái giá.
4. **Rút ra & từ khoá:** vài câu điều đáng nhớ, bảng từ khoá ngắn.
5. **Đọc sâu trong docs:** liên kết tới trang docs tương ứng (đường dẫn tuyệt đối `/docs/...`).
6. **Bài tiếp theo:** một câu nối sang bài sau. Bài chưa viết thì ghi tên, không đặt liên kết.

Độ dài mục tiêu: khoảng 1.500 đến 2.500 từ. Dài hơn thì tách bài.

## 3. Quy tắc nội dung

- **Lý do phải có nguồn** (code, lịch sử git, `docs/*.md` ở gốc repo, chủ hệ thống). Lý do tự suy ra ghi "Suy luận từ code:" và liệt kê khi báo cáo. Không bịa lý do để câu chuyện mượt hơn.
- **Hộp Khái niệm** `:::info[Khái niệm: …]` ở lần đầu khái niệm xuất hiện trong series (theo thứ tự bài), tối đa 6 dòng: nó là gì bằng lời thường, một ví dụ đời thường, vì sao cần, dùng ở đâu trong Votee. Bài sau liên kết về bài đã giải thích hoặc [Glossary](/docs/review/glossary).
- **Mổ xẻ một quyết định:** chọn các góc nhìn hợp với nội dung: vấn đề và cách ngây thơ, phương án đã xét và vì sao không chọn, lựa chọn và vì sao hợp, đánh đổi, nơi pattern được dùng lại, điều rút ra. Bảng chỉ chứa dữ kiện so sánh; lý do viết thành văn xuôi.
- **Diagram:** ưu tiên dùng lại SVG trong `website/static/img/diagrams/`. Mermaid cho sequence/flow đơn giản viết riêng cho blog. Sơ đồ phức tạp vẽ bằng `archify`, nguồn ở `website/diagrams/`. Chữ trong diagram bằng tiếng Anh; chú thích `Hình N.`, alt text và đoạn **Cách đọc** bằng tiếng Việt.
- **Code và số liệu:** trích nguyên văn từ code hiện tại, phần lược đánh dấu `// ...`, có `title=` là đường dẫn từ gốc repo. Số đo lấy từ `docs/performance.md` kèm ngữ cảnh đo (laptop, tương đối). Số minh hoạ ghi rõ là ví dụ.
- **Không nhắc ADR.**
- **Backlog:** khi viết bài mới hoặc mở rộng bài cũ, xem `_rationale-backlog.md` và xoá các mục đã được phủ.

## 4. Outline series

Sáu phần, 16 bài. Phần I dựng khung kiến trúc trước; các phần sau đi vào từng kỹ thuật bên trong khung đó. Mỗi bài nêu rõ pattern và công nghệ chính nó giải thích.

| # | Slug | Tựa | Trọng tâm |
|---|---|---|---|
| | | **I. Bài toán và kiến trúc tổng thể** | |
| 0 | `mot-nut-vote` | Một nút Vote khó hơn ta tưởng | Ba lời hứa với business, năm lực, bản đồ series |
| 1 | `chia-he-thong-o-dau` | Chia hệ thống ở đâu? | Bounded context, database-per-service, phân loại dữ liệu, HTTP hay event |
| 2 | `hexagonal-architecture` | Bên trong một service | Ports & Adapters, domain thuần, atomic SQL behind port, test kiến trúc, contract |
| | | **II. Lõi đúng đắn** | |
| 3 | `trong-tai-duy-nhat` | Ai được quyền nói "vote này được tính"? | Source of truth, transaction, READ COMMITTED, hot row |
| 4 | `bam-hai-lan-tinh-mot-lan` | Bấm hai lần, tính một lần | Idempotency key, dedup theo danh tính của sự thật |
| | | **III. Giao tiếp giữa các service** | |
| 5 | `kafka-topic-partition` | Kafka trong Votee | Topic, partition key, thứ tự, envelope, schema evolution |
| 6 | `su-kien-khong-that-lac` | Sự kiện không được phép thất lạc | Outbox, at-least-once, DLQ, retry, event-carried state transfer |
| 7 | `cong-vao-va-danh-tinh` | Cổng vào và danh tính | Envoy gateway, defense in depth, JWT/JWKS, token rotation |
| | | **IV. Tiền và quy trình nhiều bước** | |
| 8 | `thanh-toan-nhieu-provider` | Thanh toán nhiều provider | Ports & adapters, registry, snapshot, hàm chuyển trạng thái thuần, chargeback |
| 9 | `saga-hai-database` | Hai database, một vote | Saga orchestration, reservation, resolution, bulkhead, circuit breaker |
| | | **V. Đọc, đóng và sửa kết quả** | |
| 10 | `ranking-khong-lui` | Ranking chạy sau nhưng không bao giờ lùi | CQRS, projection, Lua có version, rebuild, freeze |
| 11 | `thoi-gian-la-dependency` | Thời gian cũng là một dependency | DB clock, state machine, closing barrier, handshake, ghi thêm để sửa |
| 12 | `fan-club-hay-vote-farm` | Fan club hay vote farm? | Phòng thủ nhiều lớp, proof of work, integrity review, certification |
| | | **VI. Vận hành và tổng kết** | |
| 13 | `tu-laptop-len-aws` | Từ laptop lên AWS | EKS, Helm, IRSA, NetworkPolicy, chaos test, mức kiểm chứng |
| 14 | `ban-do-design-pattern` | Bản đồ design pattern | Pattern theo bài toán, cặp dễ nhầm, pattern không dùng |
| 15 | `nhin-lai` | Nhìn lại | Đơn giản hoá có chủ đích, giới hạn, tải gấp mười lần |

`date` của bài N là `2026-12-07T08:NN` để `sortPosts: 'ascending'` xếp đúng thứ tự. Bài mới thêm sau dùng ngày đăng thật, lớn hơn mọi bài cũ.

## 5. Kiểm tra trước khi báo hoàn thành

`npm run build`, `npm run check-tone`, `npm run check-paths` trong `website`; mở `/blog` xem thứ tự bài; liệt kê các lý do "suy luận từ code" để chủ hệ thống xác nhận.
