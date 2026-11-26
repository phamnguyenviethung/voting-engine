---
title: Hướng dẫn viết tài liệu
description: Quy tắc viết cho mọi trang trong website/docs. Tệp này bị loại khỏi build (tên bắt đầu bằng "_").
---

<!--
Dành cho người viết. Đọc trước khi tạo hoặc sửa một trang. Mẫu theo loại trang: _template-business.md,
_template.md (trang kỹ thuật), _template-database.md. Câu chuyện xuyên suốt: _running-example.md.
-->

## 0. Người đọc và tiêu chí đạt

**Người đọc:** biết lập trình, web API và SQL cơ bản; chưa biết distributed systems (event, saga, consistency…) và chưa biết Votee. Đọc theo thứ tự mục lục, từ trên xuống.

Một trang đạt khi người đọc, sau khi đọc xong:

1. Nói lại được trang này giải bài toán gì và bài toán đó khó ở đâu.
2. Nói được vì sao chọn cách này mà không chọn các cách còn lại, và cái giá phải trả.
3. Tìm được đoạn code liên quan và biết đọc tiếp trang nào.

## 1. Nguyên tắc

1. **Đi từ tổng quan đến chi tiết.** Mỗi trang nằm ở một tầng: L0 là tổng quan cả hệ thống (high-level), L1 là một thành phần (service, schema), L2 là một cơ chế hoặc một bảng. Trang không dùng khái niệm mà trang đứng trước chưa dạy; nếu cần thì dùng hộp Khái niệm (mục 2).
2. **Giải thích, không chỉ liệt kê.** Bảng dùng để tra cứu hoặc so sánh. Lý do và phân tích viết bằng văn xuôi bên cạnh bảng, không nén vào một ô.
3. **Một câu chuyện xuyên suốt.** Các trang mở bằng cảnh quen thuộc từ [`_running-example.md`](./_running-example.md) để người đọc luôn biết mình đang ở đâu. Không bắt buộc nếu cảnh không tự nhiên, và không kéo dài quá ba câu.
4. **Lọc nội dung vô hại.** Với mỗi mục tự hỏi: bỏ đi thì người đọc có mất hiểu biết gì không? Nếu không thì bỏ hoặc gộp. Ví dụ bị loại: danh sách file migration, cột hiển nhiên (`created_at`, `id`), bảng file không dẫn tới hiểu biết nào về luồng.
5. **Lý do phải có nguồn.** Nguồn hợp lệ: code, lịch sử git, tài liệu hiện có, hoặc người sở hữu hệ thống xác nhận. Lý do chỉ suy ra được từ code thì ghi "Suy luận từ code:". Chưa có ghi chép thì ghi "Chưa có ghi chép về lý do" và mô tả hành vi quan sát được. Không bịa lý do.
6. **Không nhắc ADR.** Lý do thiết kế nằm ngay trong trang, không dẫn sang tài liệu quyết định riêng.
7. **Giọng văn trung tính.** Không xưng hô trực tiếp với người đọc, không dùng giọng hội thoại. Thuật ngữ kỹ thuật giữ tiếng Anh. Script `npm run check-tone` kiểm tra các từ bị cấm.

## 2. Hộp Khái niệm

Lần đầu một khái niệm xuất hiện theo thứ tự đọc, đặt một hộp ngắn ngay chỗ dùng:

```mdx
:::info[Khái niệm: Idempotency]
Làm cùng một việc nhiều lần cho kết quả như làm một lần. Giống bấm nút thang máy hai lần: thang vẫn chỉ đến một lần.
Cần thiết vì mạng có thể làm ứng dụng gửi lại yêu cầu. Trong Votee, mỗi lần bấm vote mang một mã riêng để hệ thống nhận ra bản gửi lại.
Chi tiết ở [Idempotency](../voting-service/idempotency); tra nhanh ở [Glossary](../review/glossary).
:::
```

Quy tắc: tối đa 6 dòng; gồm nó là gì bằng lời thường, một ví dụ đời thường, vì sao cần, rồi dùng ở đâu trong Votee. Các trang sau chỉ liên kết về trang nhà hoặc Glossary, không lặp lại hộp.

## 3. Mổ xẻ một quyết định

Mỗi quyết định quan trọng được phân tích đủ để người đọc tự bảo vệ được nó. Chọn góc nhìn theo nội dung, không cần dùng đủ:

| Góc nhìn | Trả lời câu hỏi | Khi nào dùng |
|---|---|---|
| Vấn đề & cách ngây thơ | Tình huống cụ thể là gì? Cách đơn giản nhất hỏng ở đâu? | Luôn dùng |
| Phương án đã xét | Mỗi cách chạy thế nào? Vì sao **không** chọn? | Khi có phương án đáng cân nhắc |
| Lựa chọn & vì sao | Vì sao cách này hợp với bài toán này? | Luôn dùng |
| Đánh đổi | Được gì, mất gì (độ phức tạp, độ trễ, chi phí vận hành, ràng buộc cho code sau)? | Luôn dùng |
| Áp dụng trong hệ thống | Dùng pattern nào, ở đâu, nơi nào khác dùng lại? | Khi quyết định là một pattern có tên |
| Rút ra | Nguyên tắc nào mang sang bài toán khác? Khi nào nên xem lại? | Khi có điều đáng nhớ |
| Từ khoá | Tên pattern, thuật ngữ để tra cứu | Luôn có ở cấp trang |

Hình thức cũng linh hoạt: bảng so sánh phương án kèm đoạn phân tích, so sánh trước và sau, dòng thời gian của một lỗi, hoặc "nếu bỏ cơ chế này thì". Bảng chỉ chứa dữ kiện để so sánh; lý do viết thành văn xuôi.

## 4. Diagram

**Khi nào vẽ.** Từ ba bên tham gia hoặc ba bước trở lên, vòng đời trạng thái, quan hệ dữ liệu, so sánh phương án có cấu trúc, và mọi đoạn giải thích dài. Diagram đứng trước, phần giải thích đọc diagram đứng sau.

**Công cụ.**

- Mermaid cho sequence, state, ER và flow đơn giản: sửa bằng text, xem được trong diff.
- Sơ đồ nhiều làn hoặc cần bố cục (bản đồ hệ thống, luồng xuyên nhiều service) vẽ bằng skill `archify` và xuất SVG vào `website/static/img/diagrams/`. Quy trình lưu nguồn và xuất SVG chốt khi vẽ sơ đồ đầu tiên.
- Sơ đồ draw.io hiện có được vẽ lại khi trang chứa nó được viết lại.

**Quy tắc.**

1. Một mức trừu tượng cho mỗi sơ đồ; khoảng 12 node trở xuống, quá thì tách.
2. Tên node và cạnh khớp tên trong code; mỗi node và cạnh truy ra được code hoặc yêu cầu.
3. Phân biệt rõ lời gọi đồng bộ và event bất đồng bộ.
4. Sau mỗi sơ đồ có hai đoạn ngắn: **Cách đọc** (từng bước nói gì, điều gì đáng chú ý) và **Sơ đồ không cho thấy** (retry, timeout, thứ tự…).
5. Chú thích `Hình N. <nội dung>`; ảnh có alt text mô tả đủ để hiểu mà không thấy ảnh.
6. Chữ trong diagram (tên node, nhãn cạnh, tiêu đề, ghi chú) viết bằng **tiếng Anh**, vì tên thành phần và thuật ngữ trong diagram trùng với code. Chú thích hình, alt text, phần "Cách đọc" và "Sơ đồ không cho thấy" vẫn viết bằng tiếng Việt. Tên nhân vật trong câu chuyện xuyên suốt viết không dấu khi làm id node (ví dụ `Binh`).

## 5. Từ khoá và tra cứu

Từ khoá là tên pattern, thuật ngữ, câu lệnh hoặc khoá cấu hình mà người đọc có thể mang đi tìm hiểu thêm (ví dụ `idempotency key`, `transactional outbox`, `ON CONFLICT DO UPDATE`). Mỗi trang có dòng **Từ khoá** trong TL;DR và một bảng ở mục "Rút ra & từ khoá": từ khoá, nghĩa một câu, nơi khác trong Votee dùng lại. Tìm kiếm nội bộ của site đánh chỉ mục các từ này.

## 6. Đường đọc

TL;DR có dòng **Cần biết trước** (liên kết các trang đứng trước). Cuối trang có **Đọc tiếp** (một đến ba liên kết, kèm một câu nói vì sao đọc trang đó tiếp theo).

## 7. Quy ước kỹ thuật

- Mã case `C1…C20` giữ cố định. Mã requirement theo module: `VOTE-F1` (chức năng), `VOTE-N1` (phi chức năng). Tiền tố: `VOTE`, `CAMP`, `IDEN`, `PAY`, `CRED`, `RES`.
- Trang `.mdx`: heading id viết `\{#c1}`; dấu `{` và `}` trong văn bản cần thoát hoặc đặt trong code.
- Đường dẫn file tính từ gốc repo. Trích code nguyên văn từ code hiện tại, phần lược bớt đánh dấu `// ...`.
- Số liệu (quota, giá, TTL) lấy từ code hoặc cấu hình; số liệu minh hoạ trong câu chuyện phải ghi rõ là ví dụ.

## 8. Kiểm tra trước khi báo hoàn thành

1. `npm run build`, `npm run check-tone`, `npm run check-paths` trong `website`.
2. Mọi đường dẫn, tên hàm, bảng, event, khoá cấu hình trong trang đều tồn tại; luồng mô tả khớp code; sơ đồ khớp code.
3. Không còn thuật ngữ nào dùng trước khi được giải thích.
4. Các lý do "suy luận từ code" được liệt kê để chủ hệ thống xác nhận.

## 9. Quy ước thuật ngữ

Thuật ngữ của ngành và keyword chính của dự án giữ nguyên tiếng Anh, **dùng thống nhất ở mọi trang**, không dịch và không đổi qua lại giữa các mục. Từ thông thường trong đời sống vẫn viết tiếng Việt.

| Giữ tiếng Anh | Không viết thành |
|---|---|
| `vote`, `free vote`, `paid vote`, `vote package` | phiếu, vote miễn phí, vote trả phí, gói vote |
| `campaign`, `candidate`, `rule set` | chương trình, thí sinh, bộ luật |
| `quota` | hạn mức |
| `ledger`, `ledger entry`, `projection`, `live ranking`, `ranking`, `final tally` | sổ ghi điểm, bút toán, bảng dẫn xuất, bảng xếp hạng, kết quả cuối cùng |
| `reservation` (`reserve`), `capture`, `release` | giữ chỗ, trừ hẳn, trả lại (khi nói về credit của saga) |
| `idempotency key`, `Voting Core`, `order`, `identity level` | mã gửi lại, nơi nhận vote, đơn hàng, mức xác minh |
| `voter`, `guest`, `admin`, `operator`, `auditor` | người bình chọn, khách, quản trị viên, người vận hành, kiểm toán viên |

Vẫn viết tiếng Việt: từ nối và giải thích, `tài khoản`, `mật khẩu`, `thanh toán`, `hoàn tiền`, `hộp thư`. Lần đầu một thuật ngữ xuất hiện có thể kèm một câu giải nghĩa bằng lời thường (hộp Khái niệm), không viết lại nó bằng tiếng Việt ở các lần sau.
