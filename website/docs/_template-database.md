---
title: <Tên schema>
description: <Một câu mô tả schema và vai trò của nó>
---

<!--
Mẫu cho trang schema. Quy tắc chung: _style-guide.md. Trang chỉ mô tả cấu trúc và hành vi của dữ liệu.
Cột hiển nhiên (`id`, `created_at`) gộp một dòng. Không liệt kê file migration.
File này bị loại khỏi build (tên bắt đầu bằng "_").
-->

:::tip[Tóm tắt]
- **Dữ liệu:** <schema giữ gì>
- **Service sở hữu:** <service duy nhất được ghi>
- **Migration:** `<đường dẫn thư mục migration>`
- **Diễn giải:** <[Bài N](/blog/<slug>)>
:::

## Sơ đồ

ER diagram, chú thích `Hình N.`.

## Bảng

### `<tên bảng>`

Vai trò và vòng đời một dòng (insert-only, cập nhật, xoá) trong một đến hai câu.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|

- **Index:** index → truy vấn sử dụng.
- **Ghi đồng thời:** câu lệnh hoặc constraint bảo vệ invariant nào.

## Invariants

| Invariant | Đảm bảo bởi |
|---|---|

## Retention

Bảng nào được dọn, theo lịch nào, bởi job nào.
