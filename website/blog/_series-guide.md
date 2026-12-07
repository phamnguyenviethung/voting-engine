---
title: Hướng dẫn viết devblog
description: Quy tắc viết cho series "Votee từ bên trong" trong website/blog. Tệp này bị loại khỏi build (tên bắt đầu bằng "_").
---

<!--
Dành cho người viết. Đọc cùng website/docs/_style-guide.md: mọi quy tắc ở đó vẫn áp dụng, trừ các điểm
ghi rõ là khác ở dưới. Nhân vật và bối cảnh dùng chung: website/docs/_running-example.md.
-->

## 0. Blog khác docs ở đâu

Docs là tài liệu tra cứu: chia theo module, mỗi trang một cơ chế, nhiều bảng. Blog là **đường đọc**: một mạch kể đi qua nhiều module để trả lời một câu hỏi lớn, rồi trỏ sang docs khi người đọc cần tra chi tiết. Một bài blog có giá trị khi nó nối được những thứ mà docs để rời: vì sao cơ chế này tồn tại, nó liên quan gì tới cơ chế ở service khác, nếu bỏ nó thì điều gì vỡ.

Người đọc giống docs: biết lập trình, web API, SQL cơ bản; chưa biết distributed systems và chưa biết Votee. Series đọc từ bài 0 trở đi; một bài không dùng khái niệm mà bài trước chưa giải thích, trừ khi đặt hộp Khái niệm.

## 1. Giọng văn

- Kể chuyện, xưng **"chúng ta"** như một nhóm kỹ sư cùng đi qua bài toán: "Chúng ta thử cách đơn giản nhất trước."
- Không xưng hô trực tiếp với người đọc và không dùng các từ giọng hội thoại mà `npm run check-tone` cấm (danh sách ở `website/scripts/check-tone.mjs`). Script này quét cả `website/blog`.
- Văn xuôi là chính. Bảng chỉ dùng để tra cứu hoặc so sánh dữ kiện; lý do luôn viết thành câu.
- Thuật ngữ theo mục 9 của `_style-guide.md` (giữ `vote`, `campaign`, `quota`, `ledger`… bằng tiếng Anh).

## 2. Cấu trúc một bài

1. **Front matter:** `slug`, `title` ("Bài N — …"), `description`, `authors: [viethung]`, `tags` (chỉ dùng tag có trong `tags.yml`), `date` tăng dần theo thứ tự bài để `sortPosts: 'ascending'` xếp đúng.
2. **Mở bài (trước `{/* truncate */}`):** một cảnh ngắn với An / Chi / Dũng và câu hỏi lớn của bài. Tối đa hai đoạn.
3. **Thân bài** theo mạch: bài toán → cách ngây thơ → nó vỡ ở đâu (cụ thể, có ví dụ) → giải pháp của Votee → cái giá → "nếu bỏ cơ chế này thì". Không bắt buộc đủ, nhưng luôn có bài toán, giải pháp và cái giá.
4. **Rút ra & từ khoá:** vài câu điều đáng nhớ, bảng từ khoá ngắn.
5. **Đọc sâu trong docs:** liên kết tới trang docs tương ứng (đường dẫn tuyệt đối `/docs/...`).
6. **Bài tiếp theo:** một câu nối sang bài sau. Bài chưa viết thì ghi tên, không đặt liên kết.

Độ dài mục tiêu: khoảng 1.500 đến 2.500 từ. Dài hơn thì tách bài.

## 3. Quy tắc giữ nguyên từ docs

- **Lý do phải có nguồn** (code, git, docs, chủ hệ thống). Lý do tự suy ra ghi "Suy luận từ code:" và liệt kê khi báo cáo. Không bịa lý do để câu chuyện mượt hơn.
- **Hộp Khái niệm** `:::info[Khái niệm: …]` ở lần đầu khái niệm xuất hiện trong series (theo thứ tự bài), tối đa 6 dòng. Bài sau liên kết về bài đã giải thích.
- **Diagram:** ưu tiên dùng lại SVG trong `website/static/img/diagrams/`. Mermaid cho sequence/flow đơn giản viết riêng cho blog. Sơ đồ phức tạp vẽ bằng `archify`, nguồn ở `website/diagrams/`. Chữ trong diagram bằng tiếng Anh; chú thích `Hình N.`, alt text và đoạn **Cách đọc** bằng tiếng Việt.
- **Code và số liệu:** trích nguyên văn từ code hiện tại, phần lược đánh dấu `// ...`, có `title=` là đường dẫn từ gốc repo. Số đo lấy từ `docs/performance.md` kèm ngữ cảnh đo (laptop, tương đối). Số minh hoạ ghi rõ là ví dụ.
- **Không nhắc ADR.**

## 4. Outline series

| # | Tựa | Câu hỏi bài trả lời |
|---|---|---|
| 0 | Một nút Vote khó hơn ta tưởng | Votee là gì, "đúng" nghĩa là gì với business, năm lực làm bài toán khó, bản đồ series |
| 1 | Ai được quyền nói "vote này được tính"? | PostgreSQL là trọng tài duy nhất; một transaction làm gì; READ COMMITTED và câu lệnh có điều kiện; hot row |
| 2 | Bấm hai lần, tính một lần | Idempotency lưu kết quả chứ không lưu response; mọi lời từ chối là cuối cùng; dedup theo danh tính của sự thật xuyên hệ thống |
| 3 | Khi tiền thật bước vào | Order giữ giá, webhook trùng/trễ, `PaymentConfirmed` là nguồn credit duy nhất, credit theo (tài khoản, campaign), hoàn tiền, chargeback thành nợ |
| 4 | Hai database, một vote: saga thay cho 2PC | Reserve, vote, capture/release; không release vì timeout; credit-service hỏi Voting Core; ABANDONED không hồi sinh |
| 5 | Sự kiện không được phép thất lạc | Transactional outbox, at-least-once, partition và thứ tự, DLQ, commit offset sau side effect; campaign snapshot qua event |
| 6 | Ranking chạy sau nhưng không bao giờ lùi | Projection, Redis Lua có version, rebuild/reconcile, advisory lock, deadlock khi rebalance |
| 7 | Thời gian cũng là một dependency | Đồng hồ DB, grace lớn hơn transaction timeout, handshake finalization, checksum, sửa kết quả bằng ghi thêm |
| 8 | Fan club hay vote farm? | Phòng thủ nhiều lớp, detectors mở review case, người quyết định, certification fail-closed |
| 9 | Từ laptop lên AWS | Compose → EKS bằng Terraform/LocalStack, edge, network policy, chaos test và bài học vận hành |
| 10 | Nhìn lại | Những gì cố ý đơn giản hoá, giới hạn hiện tại, chỗ phải thiết kế lại khi tải tăng nhiều lần |

## 5. Kiểm tra trước khi báo hoàn thành

`npm run build`, `npm run check-tone`, `npm run check-paths` trong `website`; mở `/blog` xem thứ tự bài; liệt kê các lý do "suy luận từ code" để chủ hệ thống xác nhận.
