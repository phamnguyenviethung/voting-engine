---
title: Hướng dẫn viết tài liệu
description: Quy tắc viết cho mọi trang trong website/docs. Tệp này bị loại khỏi build (tên bắt đầu bằng "_").
---

<!--
Dành cho người viết. Đọc trước khi tạo hoặc sửa một trang. Mẫu theo loại trang: _template-business.md,
_template.md (trang kỹ thuật), _template-database.md.
-->

## 0. Vai trò của docs

`website/docs` là **technical reference** của Votee: mô tả hệ thống làm gì, contract ra sao, điều gì luôn đúng, cấu hình nào điều khiển nó, nó hỏng thế nào và code nằm ở đâu. Docs không diễn giải và không tranh luận thiết kế.

Phần "vì sao" (bài toán, phương án ngây thơ, phương án đã xét, đánh đổi, câu chuyện xuyên suốt) thuộc về devblog `website/blog`. Mỗi trang docs trỏ sang bài blog diễn giải nó; bài blog trỏ về docs để tra chi tiết.

**Người đọc:** kỹ sư làm việc trên Votee hoặc đọc blog rồi cần tra chi tiết. Biết lập trình, SQL, HTTP và các thuật ngữ distributed systems đã có trong [Glossary](./review/glossary).

Một trang đạt khi người đọc tìm ra nhanh: hành vi của thành phần, invariant, contract (API, event, bảng), cấu hình, failure mode và file code tương ứng.

## 1. Nguyên tắc

1. **Mô tả, không diễn giải.** Viết hệ thống làm gì và đảm bảo gì. Không có phần phương án ngây thơ, phương án đã xét, đánh đổi, "rút ra", câu hỏi thường gặp hay câu chuyện mở đầu. Không dùng hộp Khái niệm; thuật ngữ tra ở [Glossary](./review/glossary).
2. **Cấu trúc cố định.** Mỗi trang theo đúng một template; section không áp dụng thì bỏ hẳn, không ghi "Không áp dụng".
3. **Ưu tiên dạng tra cứu.** Bảng, danh sách, đoạn code, sơ đồ. Văn xuôi chỉ dùng cho mô tả luồng hoặc hành vi mà bảng không diễn đạt được, mỗi đoạn ngắn.
4. **Chính xác với code.** Mọi tên hàm, file, bảng, cột, event, khoá cấu hình, mã lỗi và số liệu đều có trong code hiện tại. Trích code nguyên văn, phần lược đánh dấu `// ...`.
5. **Không có rationale.** Không viết "vì", "để tránh", "thay vì" khi mục đích là biện minh cho thiết kế. Được phép nêu **chức năng** của một cơ chế (ví dụ "unique index này chặn hai vote cho cùng một idempotency key") vì đó là mô tả hành vi.
6. **Không nhắc ADR.**
7. **Giọng trung tính.** Không xưng hô, không "chúng ta", không giọng hội thoại. Thuật ngữ kỹ thuật giữ tiếng Anh. `npm run check-tone` kiểm tra.

## 2. Liên kết với blog

Khung Tóm tắt đầu trang có dòng **Diễn giải** liên kết tới bài blog giải thích thiết kế. Chữ của liên kết là tựa ngắn của bài (bảng mục 4 trong `website/blog/_series-guide.md`), không phải số bài, để chèn hoặc đánh số lại bài không phải sửa docs: `[Data modeling](/blog/de-database-giu-luat)`. Trang không có bài tương ứng thì bỏ dòng này.

## 3. Diagram

**Khi nào vẽ.** Luồng từ ba bên tham gia hoặc ba bước trở lên, vòng đời trạng thái, quan hệ dữ liệu.

**Công cụ.** Mermaid cho sequence, state, ER và flow đơn giản. Sơ đồ nhiều làn vẽ bằng skill `archify`, nguồn ở `website/diagrams/`, xuất SVG vào `website/static/img/diagrams/`.

**Quy tắc.**

1. Một mức trừu tượng cho mỗi sơ đồ; khoảng 12 node trở xuống.
2. Tên node và cạnh khớp tên trong code.
3. Phân biệt lời gọi đồng bộ và event bất đồng bộ.
4. Chú thích `Hình N. <nội dung>`; ảnh có alt text mô tả đủ để hiểu mà không thấy ảnh.
5. Sau sơ đồ là danh sách bước đánh số khớp với sơ đồ, mỗi bước một dòng. Retry, timeout và thứ tự không vẽ được ghi trong danh sách hoặc ở section Failure modes.
6. Chữ trong diagram viết tiếng Anh; chú thích, alt text và danh sách bước viết tiếng Việt.

## 4. Quy ước kỹ thuật

- Mã case `C1…C20` giữ cố định, heading id viết `\{#c1}` trong `.mdx`. Mã requirement theo module: `VOTE-F1` (chức năng), `VOTE-N1` (phi chức năng). Tiền tố: `VOTE`, `CAMP`, `IDEN`, `PAY`, `CRED`, `RES`.
- Trong `.mdx`, dấu `{` và `}` trong văn bản cần thoát hoặc đặt trong code.
- Đường dẫn file tính từ gốc repo.
- Số liệu (quota, giá, TTL, timeout) lấy từ code hoặc cấu hình và ghi kèm khoá cấu hình nếu có.
- Không đổi URL hoặc doc ID của trang đã có: blog và các trang khác liên kết vào đó.

## 5. Kiểm tra trước khi báo hoàn thành

1. `npm run build`, `npm run check-tone`, `npm run check-paths` trong `website`.
2. Mọi đường dẫn, tên hàm, bảng, event, khoá cấu hình trong trang đều tồn tại; luồng và sơ đồ khớp code.

## 6. Quy ước thuật ngữ

Thuật ngữ của ngành và keyword chính của dự án giữ nguyên tiếng Anh, **dùng thống nhất ở mọi trang và mọi bài blog**, không dịch và không đổi qua lại. Từ thông thường vẫn viết tiếng Việt.

| Giữ tiếng Anh | Không viết thành |
|---|---|
| `vote`, `free vote`, `paid vote`, `vote package` | phiếu, vote miễn phí, vote trả phí, gói vote |
| `campaign`, `candidate`, `rule set` | chương trình, thí sinh, bộ luật |
| `quota` | hạn mức |
| `ledger`, `ledger entry`, `projection`, `live ranking`, `ranking`, `final tally` | sổ ghi điểm, bút toán, bảng dẫn xuất, bảng xếp hạng, kết quả cuối cùng |
| `reservation` (`reserve`), `capture`, `release` | giữ chỗ, trừ hẳn, trả lại (khi nói về credit của saga) |
| `idempotency key`, `Voting Core`, `order`, `identity level` | mã gửi lại, nơi nhận vote, đơn hàng, mức xác minh |
| `voter`, `admin`, `operator`, `auditor` | người bình chọn, quản trị viên, người vận hành, kiểm toán viên |

Vẫn viết tiếng Việt: từ nối, `tài khoản`, `mật khẩu`, `thanh toán`, `hoàn tiền`, `hộp thư`.
