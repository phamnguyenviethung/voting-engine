---
title: <Tên thành phần hoặc cơ chế>
description: <Một câu mô tả thành phần, dùng cho SEO và search>
---

<!--
Mẫu cho trang kỹ thuật (service, cơ chế, kiến trúc). Quy tắc chung: _style-guide.md.
Giữ thứ tự section; section không áp dụng thì bỏ hẳn. Trang chỉ mô tả hệ thống, không có rationale.
Trang schema dùng _template-database.md; trang nghiệp vụ dùng _template-business.md.
File này bị loại khỏi build (tên bắt đầu bằng "_").
-->

:::tip[Tóm tắt]
- **Trách nhiệm:** <một câu>
- **Invariant chính:** <điều luôn đúng>
- **Case:** <[C<n>](../business/<module>#c<n>)>
- **Code:** `<đường dẫn package/file chính>`
- **Diễn giải:** <[Bài N](/blog/<slug>)>
:::

## Phạm vi

Thành phần làm gì và không làm gì; case nghiệp vụ nó xử lý.

## Luồng

Sơ đồ, chú thích `Hình N.`, rồi danh sách bước đánh số.

## Invariants

| Invariant | Đảm bảo bởi (constraint / transaction / code) |
|---|---|

## Data model

Bảng và cột liên quan; liên kết sang trang schema thay vì lặp lại.

## Contract

API (method, path, request, response, mã lỗi), event (topic, key, payload), port.

## Cấu hình

| Khoá | Mặc định | Ý nghĩa |
|---|---|---|

## Failure modes

| Tình huống | Hành vi | Phục hồi |
|---|---|---|

## Code

| File / symbol | Vai trò |
|---|---|

Trích đoạn ngắn (≤ 30 dòng) của critical path, có `title="đường/dẫn"`.

## Testing

| Test | Kiểm chứng |
|---|---|

## Observability

| Metric / log | Ý nghĩa |
|---|---|

## Liên quan

- <trang docs liên quan>
