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
- **Viết về thiết kế hiện tại, không kể lịch sử thay đổi.** Bài nói hệ thống hiện được gì và đánh đổi gì. Không kể "trước đây làm X, gặp lỗi, đổi sang Y", không trích commit để kể chuyện sửa lỗi. Phương án ngây thơ và phương án đã xét chỉ dùng để so với thiết kế hiện tại. Một sự cố hay kết quả chaos test chỉ nhắc như bằng chứng cho một invariant đang đúng, gói trong một câu.
- **Không nhắc ADR.**
- **Backlog:** khi viết bài mới hoặc mở rộng bài cũ, xem `_rationale-backlog.md` và xoá các mục đã được phủ.

## 4. Outline series

Bảy phần, 20 bài. Phần I giới thiệu sản phẩm và kiến trúc, chỉ mô tả, không phân tích. Từ phần II, mỗi bài lấy một câu hỏi thiết kế và nêu rõ pattern, công nghệ chính nó giải thích.

| # | Slug | Tựa | Trọng tâm |
|---|---|---|---|
| | | **I. Làm quen với Votee** | |
| 0 | `votee-la-gi` | Votee là gì | Sản phẩm, actor, vòng đời campaign, free/paid vote, kết quả, phạm vi |
| 1 | `kien-truc-tong-quan` | Kiến trúc tổng quan | Thành phần, công nghệ, đường đi của vote và của credit, triển khai, lộ trình series |
| | | **II. Bài toán và khung kiến trúc** | |
| 2 | `mot-nut-vote` | Một nút Vote khó hơn ta tưởng | Ba lời hứa, năm lực, ba nguyên tắc |
| 3 | `chia-he-thong-o-dau` | Chia hệ thống ở đâu? | Bounded context, database-per-service, phân loại dữ liệu, HTTP hay event |
| 4 | `hexagonal-architecture` | Bên trong một service | Ports & Adapters, domain thuần, atomic SQL behind port, test kiến trúc, contract |
| | | **III. Lõi đúng đắn** | |
| 5 | `trong-tai-duy-nhat` | Ai được quyền nói "vote này được tính"? | Source of truth, transaction, READ COMMITTED, quota, hot row |
| 6 | `bam-hai-lan-tinh-mot-lan` | Bấm hai lần, tính một lần | Idempotency key, dedup theo danh tính của sự thật |
| 7 | `de-database-giu-luat` | Để database giữ luật | Constraint, trigger insert-only, kiểu dữ liệu, index một phần, khoá ngoại, migration |
| | | **IV. Giao tiếp giữa các service** | |
| 8 | `kafka-topic-partition` | Kafka trong Votee | Topic, partition key, thứ tự, envelope, schema evolution |
| 9 | `su-kien-khong-that-lac` | Sự kiện không được phép thất lạc | Outbox, polling relay, at-least-once, DLQ, retry, event-carried state transfer |
| 10 | `cong-vao-va-danh-tinh` | Cổng vào và danh tính | Envoy gateway, retry policy, defense in depth, JWT/JWKS, token rotation |
| | | **V. Tiền và quy trình nhiều bước** | |
| 11 | `thanh-toan-nhieu-provider` | Thanh toán nhiều provider | Ports & adapters, registry, snapshot, hàm chuyển trạng thái thuần, chargeback |
| 12 | `saga-hai-database` | Hai database, một vote | Saga orchestration, reservation, resolution, bulkhead, circuit breaker |
| | | **VI. Đọc, đóng và sửa kết quả** | |
| 13 | `ranking-khong-lui` | Ranking chạy sau nhưng không bao giờ lùi | CQRS, projection, Lua có version, rebuild, freeze |
| 14 | `thoi-gian-la-dependency` | Thời gian cũng là một dependency | DB clock, state machine, closing barrier, handshake, ghi thêm để sửa |
| 15 | `fan-club-hay-vote-farm` | Fan club hay vote farm? | Phòng thủ nhiều lớp, danh tính, proof of work, integrity review, certification |
| | | **VII. Kiểm chứng, vận hành và tổng kết** | |
| 16 | `kiem-thu-tren-ha-tang-that` | Kiểm thử trên hạ tầng thật | Hạ tầng thật, fake ở ranh giới mạng, barrier, invariant, các tầng test |
| 17 | `tu-laptop-len-aws` | Từ laptop lên AWS | Đóng gói, EKS, Helm, IRSA, NetworkPolicy, edge, chaos test, mức kiểm chứng |
| 18 | `ban-do-design-pattern` | Bản đồ design pattern | Pattern theo bài toán, cặp dễ nhầm, pattern không dùng |
| 19 | `nhin-lai` | Nhìn lại | Đơn giản hoá có chủ đích, giới hạn, tải gấp mười lần |

Tên file là `NN-<slug>.mdx` và `date` của bài N là `2026-12-07T08:NN` để `sortPosts: 'ascending'` xếp đúng thứ tự. Chèn bài vào giữa series thì đánh số lại tên file, `title` và `date`, và các liên kết `[bài N](/blog/<slug>)` trong blog; slug không bao giờ đổi. Docs liên kết bài bằng tựa, nên không phải sửa.

## 5. Kiểm tra trước khi báo hoàn thành

`npm run build`, `npm run check-tone`, `npm run check-paths` trong `website`; mở `/blog` xem thứ tự bài; liệt kê các lý do "suy luận từ code" để chủ hệ thống xác nhận.
