---
title: <Tên module>
sidebar_position: <N>
description: <Một câu mô tả module, dùng cho SEO và search>
---

<!--
Mẫu chuẩn cho MỌI trang module. Giữ nguyên thứ tự và tên section để người đọc luôn biết
tìm thông tin ở đâu. Section không áp dụng thì ghi "Không áp dụng" kèm lý do, không xoá.
File này bị loại khỏi build (tên bắt đầu bằng "_").
-->

:::tip[TL;DR]
- **Làm gì:** <một câu>
- **Invariant chính:** <điều luôn đúng>
- **Code:** `<đường dẫn package/file chính>`
:::

## 1. Bối cảnh & yêu cầu

Yêu cầu (từ ADR hoặc tài liệu kiến trúc) và lý do bài toán khó: concurrency, failure, thời gian.

## 2. Thiết kế

- Diagram (Mermaid).
- Các quyết định chính, mỗi quyết định một dòng "vì sao".
- Alternatives đã cân nhắc và lý do không chọn → link ADR.

## 3. Invariants

| Invariant | Ai đảm bảo (constraint / transaction / code) |
|---|---|

## 4. Data model / DB

Bảng, khoá, constraint, index liên quan; migration nào tạo ra chúng.

## 5. Code walkthrough

| File | Vai trò |
|---|---|

Trích đoạn ngắn (≤ 30 dòng) của critical path, có `title="đường/dẫn"`.

## 6. Failure modes

| Tình huống | Hệ thống làm gì | Phục hồi |
|---|---|---|

## 7. Testing

| Test | Chứng minh điều gì |
|---|---|

Lệnh chạy.

## 8. Observability

Metric / log liên quan.

## 9. Câu hỏi thường gặp

<details>
<summary>Câu hỏi?</summary>

Giải đáp.

</details>

## 10. Tham chiếu

- ADR, file, trang liên quan.
