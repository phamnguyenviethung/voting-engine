---
title: <Tên schema hoặc nhóm bảng>
sidebar_position: <N>
description: <Một câu mô tả schema và vai trò của nó>
---

<!--
Mẫu cho trang cơ sở dữ liệu. Quy tắc chung: _style-guide.md. Đi từ tổng quan đến chi tiết:
nguyên tắc chung → schema → từng bảng. Lọc bỏ nội dung vô hại: không liệt kê file migration hay cột hiển nhiên.
Chỉ giải thích từng cột khi lựa chọn không hiển nhiên; cột trivial gộp thành một dòng.
File này bị loại khỏi build (tên bắt đầu bằng "_").
-->

:::tip[TL;DR]
- **Schema này giữ gì:** <một câu>
- **Ai ghi:** <service sở hữu>
- **Ràng buộc quan trọng nhất:** <điều DB tự bảo đảm>
- **Giải case:** <C<n>, C<m>>
- **Cần biết trước:** <liên kết trang nguyên tắc chung và trang đứng trước>
- **Từ khoá:** `<từ khoá 1>`, `<từ khoá 2>`
:::

## 1. Vai trò của schema

Schema trả lời bài toán nào, vì sao tách thành schema riêng, dữ liệu nào là nguồn sự thật (authoritative), dữ liệu nào là bản sao hoặc dữ liệu dẫn xuất.

## 2. Bức tranh chung

ER diagram, rồi hai đoạn ngắn:

- **Cách đọc:** quan hệ nào quan trọng, vì sao bảng này tách khỏi bảng kia.
- **Sơ đồ không cho thấy:** ràng buộc không vẽ được (unique có điều kiện, trigger, thứ tự ghi).

## 3. Từng bảng

### `<tên bảng>`

- **Vai trò:** bảng giữ gì, vòng đời của một dòng (tạo, đổi, xoá hay chỉ thêm).
- **Phương án thiết kế đã xét:** ví dụ một bảng hay hai bảng, ghi đè hay chỉ thêm; vì sao chọn cách hiện tại và đánh đổi.

| Cột | Kiểu | Vì sao chọn | Ràng buộc |
|---|---|---|---|

Cột trivial được gộp: `<danh sách cột>` (không có lựa chọn đáng bàn).

- **Index:** index nào phục vụ truy vấn nào; không có truy vấn thì không liệt kê.
- **Đồng thời (concurrency):** ràng buộc hoặc câu lệnh nào bảo vệ invariant nào, và điều gì xảy ra khi bị vi phạm.
- **Rút ra:** nguyên tắc thiết kế mang sang bảng khác.

## 4. Quyết định xuyên các bảng

Các lựa chọn lặp lại trong schema (kiểu id, kiểu thời gian, `text` kèm check hay enum, `jsonb` hay cột riêng, append-only bằng trigger…) viết một lần ở trang nguyên tắc chung; ở đây chỉ nêu ngoại lệ và liên kết về đó.

## 5. Rút ra & từ khoá

| Từ khoá | Nghĩa (một câu) | Nơi khác trong Votee dùng lại |
|---|---|---|

## 6. Tham chiếu & đọc tiếp

- Trang kỹ thuật dùng các bảng này và case tương ứng.
- **Đọc tiếp:** <trang> (<một câu vì sao đọc trang này tiếp theo>).
