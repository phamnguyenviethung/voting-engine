---
title: <Tên module nghiệp vụ>
sidebar_label: <Nhãn ngắn>
description: <Một câu mô tả các tình huống và điều hệ thống phải bảo đảm>
---

<!--
Mẫu cho trang nghiệp vụ (business/). Quy tắc chung: _style-guide.md. Viết cho người ngoài ngành: giải thích
khái niệm nghiệp vụ từ đầu, không nhắc cơ chế kỹ thuật ở trang này (chỉ liên kết sang trang kỹ thuật).
Giữ thứ tự section. Mã case C<n> cố định; heading id viết \{#c<n>} trong .mdx.
File này bị loại khỏi build (tên bắt đầu bằng "_").
-->

:::tip[TL;DR]
- **Tình huống của nhóm này:** [C<n>](#c<n>), [C<m>](#c<m>).
- **Bài toán:** <một câu>
- **Điều luôn đúng:** <một đến ba câu>
- **Cần biết trước:** <liên kết các trang đứng trước>
- **Từ khoá:** <thuật ngữ nghiệp vụ để tra cứu>
:::

## 1. Bài toán

Mở bằng cảnh của nhân vật trong `_running-example.md`, rồi giải thích bằng lời thường: khái niệm nghiệp vụ là gì, ai cần nó, vì sao khó. Có thể đặt hộp Khái niệm cho thuật ngữ nghiệp vụ lần đầu xuất hiện.

## 2. Yêu cầu

| Mã | Yêu cầu | Loại | Tình huống |
|---|---|---|---|
| `<MODULE>-F1` | <điều hệ thống phải làm> | Chức năng | [C<n>](#c<n>) |
| `<MODULE>-N1` | <độ chính xác, độ trễ, khả năng chịu lỗi, khả năng giải trình> | Phi chức năng | [C<m>](#c<m>) |

## 3. Phạm vi

### Trong phạm vi

### Ngoài phạm vi

Mỗi mục ngoài phạm vi nói rõ vì sao nằm ngoài (chưa cần, nằm ở hệ thống khác, cố ý bỏ).

### Giả định

## 4. Luồng chính (happy path)

Diagram (sequence hoặc flow), rồi các bước đánh số theo góc nhìn người dùng và vận hành. Các bước nêu quy tắc nghiệp vụ được áp dụng ở mỗi bước.

## 5. Các tình huống bất thường (edge case)

### C<n>. <Tên tình huống> \{#c<n>}

- **Tình huống:** điều xảy ra trong thực tế, có số liệu nếu có.
- **Điều cần bảo đảm:** hành vi mong đợi, nói được bằng ngôn ngữ nghiệp vụ.
- **Vì sao cách đơn giản không đủ:** cách đơn giản nhất và hậu quả của nó.
- **Cách giải (kỹ thuật):** liên kết trang kỹ thuật giải case này.

## 6. Quy tắc nghiệp vụ

| Quy tắc | Mô tả | Tình huống |
|---|---|---|

## 7. Giới hạn đã biết & câu hỏi chưa chốt

Những gì hệ thống chưa làm hoặc đang là chính sách vận hành thay vì ràng buộc trong code. Mục chưa có câu trả lời ghi rõ ai quyết định.

## 8. Tham chiếu & đọc tiếp

- **Trang kỹ thuật giải các tình huống:**

| Trang kỹ thuật | Giải case |
|---|---|

- **Đọc tiếp:** <trang> (<một câu vì sao đọc trang này tiếp theo>).
