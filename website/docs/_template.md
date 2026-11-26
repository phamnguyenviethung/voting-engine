---
title: <Tên module>
sidebar_position: <N>
description: <Một câu mô tả module, dùng cho SEO và search>
---

<!--
Mẫu cho trang kỹ thuật (service, cơ chế, kiến trúc). Quy tắc chung: _style-guide.md.
Giữ thứ tự section để người đọc biết tìm gì ở đâu. Section không áp dụng thì ghi "Không áp dụng" kèm lý do.
Cách phân tích trong section 2 chọn theo nội dung (xem _style-guide.md mục 3), không cần dùng đủ mọi góc nhìn.
Trang schema và bảng dùng _template-database.md; trang nghiệp vụ dùng _template-business.md.
File này bị loại khỏi build (tên bắt đầu bằng "_").
-->

:::tip[TL;DR]
- **Làm gì:** <một câu>
- **Invariant chính:** <điều luôn đúng>
- **Giải case:** <C<n>, C<m>: mã case, định nghĩa ở trang module trong business/>
- **Code:** `<đường dẫn package/file chính>`
- **Cần biết trước:** <liên kết các trang đứng trước>
- **Từ khoá:** `<từ khoá 1>`, `<từ khoá 2>`
:::

## 1. Bối cảnh & case cần giải

Một đến ba câu đặt nhân vật trong `_running-example.md` vào đúng tình huống, rồi nêu bài toán tổng quát.

Bảng case: mỗi dòng là một tình huống cụ thể (có số liệu nếu có), cho biết cách ngây thơ hỏng ở đâu và quyết định nào ở section 2 giải nó.

| Case | Tình huống | Cách ngây thơ và vì sao hỏng | Giải ở |
|---|---|---|---|
| [C<n>](../business/<module>#c<n>) | <điều xảy ra trong thực tế> | <cách đơn giản nhất và lý do nó sai> | <quyết định ở section 2> |

## 2. Thiết kế

### 2.1 Sơ đồ tổng quan

Diagram (Mermaid, hoặc SVG vẽ bằng `archify` cho sơ đồ nhiều làn), rồi hai đoạn ngắn:

- **Cách đọc:** từng bước nói gì, điều gì đáng chú ý.
- **Sơ đồ không cho thấy:** retry, timeout, thứ tự, những gì cố ý bỏ qua.

### 2.2 Quyết định: <tên quyết định>

Lặp lại cho từng quyết định quan trọng. Dùng các góc nhìn phù hợp, theo thứ tự tự nhiên của nội dung:

- **Vấn đề & cách ngây thơ:** tình huống, cách đơn giản nhất và nó hỏng ở đâu.
- **Phương án đã xét:** mỗi cách chạy thế nào, được gì, mất gì, vì sao không chọn. Bảng so sánh chứa dữ kiện; phân tích viết thành văn xuôi.
- **Lựa chọn & vì sao:** vì sao hợp với bài toán này. Lý do phải có nguồn (xem `_style-guide.md` mục 1.5).
- **Đánh đổi:** được gì, mất gì, ràng buộc cho code về sau.
- **Áp dụng trong hệ thống:** pattern nào, ở file nào, nơi khác dùng lại.
- **Rút ra:** nguyên tắc mang sang bài toán khác; khi nào nên xem lại quyết định.

## 3. Invariants

| Invariant | Ai đảm bảo (constraint / transaction / code) | Case |
|---|---|---|

## 4. Data model

Chỉ các bảng và cột gắn với quyết định ở section 2, và vì sao chúng được thiết kế như vậy. Mô tả đầy đủ từng bảng nằm ở trang schema trong mục Cơ sở dữ liệu; liên kết sang đó, không lặp lại.

## 5. Code walkthrough

Chỉ liệt kê file nào giúp hiểu luồng. Trích đoạn ngắn (≤ 30 dòng) của critical path, có `title="đường/dẫn"`, kèm câu nói đoạn code nằm ở đâu trong luồng.

| File | Vai trò |
|---|---|

## 6. Failure modes

| Tình huống | Hệ thống làm gì | Phục hồi |
|---|---|---|

## 7. Testing

| Test | Chứng minh điều gì |
|---|---|

Lệnh chạy.

## 8. Observability

Metric và log liên quan, và đọc chúng thế nào khi có sự cố.

## 9. Câu hỏi thường gặp

<details>
<summary>Câu hỏi?</summary>

Giải đáp.

</details>

## 10. Rút ra & từ khoá

Một đến ba điều đáng nhớ nhất của trang, rồi bảng tra cứu.

| Từ khoá | Nghĩa (một câu) | Nơi khác trong Votee dùng lại |
|---|---|---|

## 11. Tham chiếu & đọc tiếp

- File và trang liên quan.
- **Đọc tiếp:** <trang> (<một câu vì sao đọc trang này tiếp theo>).
