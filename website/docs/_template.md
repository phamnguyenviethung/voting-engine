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
- **Giải case:** <C<n>, C<m>: mã case, định nghĩa ở trang module trong business/>
- **Code:** `<đường dẫn package/file chính>`
:::

## 1. Bối cảnh & case cần giải

Một đến hai câu bối cảnh, rồi bảng case. Mỗi dòng là một tình huống cụ thể (có số liệu nếu có) và phải trả lời: cách ngây thơ hỏng ở đâu, và quyết định nào ở section 2 giải nó.

| Case | Tình huống | Cách ngây thơ và vì sao hỏng | Giải ở |
|---|---|---|---|
| [C<n>](../business/<module>#c<n>) | <điều xảy ra trong thực tế> | <cách đơn giản nhất và lý do nó sai> | <quyết định ở section 2> |

## 2. Thiết kế

- Diagram (Mermaid).
- Các quyết định chính, mỗi quyết định một dòng "vì sao" và một ô **Case** (quyết định này giải case nào).

| Quyết định | Vì sao | Case |
|---|---|---|
- Alternatives đã cân nhắc và lý do không chọn.

## 3. Invariants

| Invariant | Ai đảm bảo (constraint / transaction / code) | Case |
|---|---|---|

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

- File và trang liên quan.
