---
title: Rationale chờ viết vào blog
description: Lý do thiết kế đã gỡ khỏi website/docs nhưng chưa có bài blog nào phủ. Tệp này bị loại khỏi build (tên bắt đầu bằng "_").
---

<!--
Danh sách ghi chú, chưa phải nội dung. Mỗi mục: quyết định, lý do như docs từng ghi (kèm nguồn), bài blog phù hợp
để viết vào. Nội dung gốc đầy đủ nằm trong lịch sử git của trang docs tương ứng (trước commit chuyển docs sang
technical reference). Mục "Suy luận từ code" phải được chủ hệ thống xác nhận trước khi viết.
Khi một mục đã được viết vào blog, xoá mục đó khỏi file này.
-->

## Nghiệp vụ

| Quyết định | Lý do docs từng ghi | Trang gốc | Bài phù hợp |
|---|---|---|---|
| Thêm candidate bị khoá khi campaign bắt đầu nhận vote; chỉ được kéo dài giờ đóng | Vote đã nhận có thể nằm ngoài giờ mới hoặc thuộc candidate đã bị đổi | `business/campaign.mdx` (C9) | 11 |
| Rule set được Voting Core kiểm tra ngay khi lưu ở campaign-service | Campaign-service chấp nhận rule mà Voting Core từ chối thì campaign kẹt ở trạng thái không ai dùng được | `business/campaign.mdx` (C9) | 6 hoặc 11 |
| Chargeback không thu hồi credit đã cấp, ghi thành nợ | Thu hồi làm số dư âm và đòi huỷ vote đã tính, mâu thuẫn nguyên tắc insert-only; bỏ qua thì người dùng vừa vote vừa lấy lại tiền | `business/payment.mdx` (C15) | 8 (đã nêu một phần) |
| Pre-account takeover: tài khoản chưa xác minh bị xoá khi chủ hộp thư đăng nhập Google; tài khoản đặc quyền không tự liên kết | Tự gắn Google vào tài khoản chưa xác minh để lại mật khẩu của kẻ đăng ký giữ chỗ | `business/identity.mdx` (C20) | 7 hoặc 12 |
| Quota OTP dùng chung giữa các `purpose`, backoff tăng dần | Khoảng chờ cố định hoặc quota riêng theo tính năng cho phép xen kẽ endpoint để nhân ba lượng thư rác | `business/identity.mdx` (C20) | 12 |
| Đếm lần đoán sai trước khi so mật khẩu | Đếm sau khi so thì 100 yêu cầu song song đều qua kiểm tra trước khi bộ đếm tăng | `business/identity.mdx` (C20) | 12 |
| Không định danh voter bằng cookie, email thô hay thẻ thanh toán | Xoá cookie là có quota mới; một người có nhiều email; thẻ không xác định được người | `business/identity.mdx` (C8) | 7 |
| Review case xác nhận huỷ vote theo lô, mỗi lô một phiên bản kết quả | Huỷ từng vote thì một vụ hàng trăm vote thành hàng trăm phiên bản cho auditor đọc | `business/results.mdx` (C18) | 12 (kiểm tra mức đã nêu) |
| Thời gian xem xét trước khi công bố chính thức | Công bố ngay khi chốt thì mọi phát hiện sau đó thành đính chính công khai | `business/results.mdx` (C18) | 12 (kiểm tra mức đã nêu) |

## Kiến trúc

| Quyết định | Lý do docs từng ghi | Trang gốc | Bài phù hợp |
|---|---|---|---|
| Envoy chỉ retry `GET`, cấm retry `POST`/`PUT` | Tránh timeout ambiguity (gửi trùng khi kết nối đứt ngay sau `COMMIT` ở endpoint không có `Idempotency-Key`) và retry storm khi upstream chậm | `architecture/communication/sync-resilience.mdx` | 7 hoặc 4 |
| `voting-api` tính sẵn `credit_amount` và gửi cho credit-service | credit-service không phụ thuộc rule set | `architecture/bounded-contexts.mdx`, `architecture/flows/paid-vote.mdx` | 9 |
| JWKS giữ khoá cũ thêm `25m` (`15m` TTL + `10m`) khi xoay khoá | Không làm gián đoạn phiên đang dùng (bài 7 đã nhắc con số, kiểm tra đã nêu lý do chưa) | `architecture/communication/sync-resilience.mdx` | 7 |
| Kafka consumer Go: `SessionTimeout = 15s`, `BlockRebalanceOnPoll` | Phát hiện worker chết nhanh hơn mặc định `45s`; không cắt ngang batch đang ghi | `architecture/event-catalog/idempotency-and-dlq.mdx` | 5 hoặc 6 |
| Ghi đồng bộ `201` thay vì nhận vote qua Kafka `202` | Trả lời dứt khoát ngay lúc request, giữ paid vote saga đơn giản trong tải mục tiêu 1.000 đến 5.000 vote/giây | `architecture/bounded-contexts/storage-roles.mdx` | 3 hoặc 15 |
| `invalidationBatch = 500` | Không tạo một phiên bản tally cho từng vote, vẫn giữ transaction dưới `5s` (bài 12 đã nhắc lô, kiểm tra đã nêu lý do chưa) | `architecture/flows/correction.mdx` | 12 |
| Phân tích mở rộng trong FAQ cũ (đã xoá): counter toàn campaign gây tranh chấp một row và các phương án (sharded counter, cắt bằng projection, phân bổ budget theo khối); tách schema `credit` sang database riêng không đổi code; gắn trace context OpenTelemetry qua outbox và Kafka header; CDC (Debezium) so với polling relay | Như mô tả | `review/faq.mdx` (đã xoá) | 15, 14 |

## Database

| Quyết định | Lý do docs từng ghi | Trang gốc | Bài phù hợp |
|---|---|---|---|
| Ba kiểu id (`uuid` ứng dụng sinh, `bigint` identity, `text`) | Id sinh ở bất cứ đâu, không lộ số lượng; `bigint` tự tăng chỉ có sau khi chèn và dễ đoán | `database/principles.mdx` | 2 hoặc bài mới về data modeling |
| `timestamptz` + `now()` của database | Biên khung giờ đúng bất kể máy và múi giờ; mọi service đồng ý về biên | `database/principles.mdx` | 11 |
| `text` + `CHECK` thay vì `ENUM` | `ENUM` khó đổi khi đã có dữ liệu; thêm giá trị là một migration nhỏ (Suy luận từ DDL: danh sách lặp ở constraint và code) | `database/principles.mdx` | bài mới về data modeling |
| `jsonb` cho dữ liệu đọc nguyên khối, cột riêng cho dữ liệu cần `CHECK`; `checkout_fields` là `json` | `jsonb` không giữ thứ tự khoá mà provider ký theo thứ tự | `database/principles.mdx` | 8 hoặc bài mới |
| Tiền là `bigint` đơn vị nhỏ nhất | Không có sai số làm tròn | `database/principles.mdx` | 8 |
| Invariant khai báo bằng constraint | Đúng đắn không phụ thuộc mọi đường code đều nhớ kiểm tra; SQL tay chạy ngoài code | `database/principles.mdx` | 3 |
| Index một phần cho dòng chưa xử lý | Index nhỏ, không phình khi dòng đã xong chất đống | `database/principles.mdx` | 6 |
| Không có khoá ngoại xuyên schema; `credit_reservation` không có FK tới `credit_account` | Tách schema sang database riêng không cần đổi code; chèn reservation trước khi chạm số dư | `database/principles.mdx` | 1, 9 |
| Hai công cụ migration (goose, Flyway) | Mỗi service tự triển khai và migrate độc lập | `database/migrations.mdx` | 13 |
| Migration `V2` của credit dừng khi còn dữ liệu cũ | Không phát minh campaign cho số dư cũ | `database/migrations.mdx` | 8 hoặc 13 |
| Backfill `email_canonical` bằng Java migration gọi `Email.canonical()` | Quy tắc chuẩn hoá chỉ có một nơi | `database/migrations.mdx` | 12 |

## Hạ tầng và kiểm thử

| Quyết định | Lý do docs từng ghi | Trang gốc | Bài phù hợp |
|---|---|---|---|
| `spring.Dockerfile` chỉ copy `platform-common` và module đích (`-N install`) thay vì publish `platform-common` lên registry | Không vận hành registry, giữ PR nguyên tử; thay đổi một service không phá cache của service khác | `infra/docker-and-ci.mdx` | 13 |
| Một `go.Dockerfile` ba target | Không lặp cấu hình download module; mỗi image một binary | `infra/docker-and-ci.mdx` | 13 |
| CloudFront `CachingDisabled` cho vote và ranking | Kết quả sai lệch nguy hiểm hơn tải thêm | `infra/aws-edge-and-operations.mdx` | 13 |
| Test trên hạ tầng thật, không mock DB; fake ở ranh giới network; barrier cho concurrency test; kiểm invariant trên dữ liệu | Bug quan trọng nằm ở locking, constraint, isolation; response đúng nhưng dữ liệu lệch vẫn là bug | `testing/strategy.mdx` | 13 hoặc bài mới về testing |
| Polling relay thay vì CDC | Chỉ cần PostgreSQL; Debezium thêm Kafka Connect, nặng so với quy mô hiện tại | `voting-service/outbox.mdx` | 6 (bài 14 đã nhắc) |

## Voting Core

| Quyết định | Lý do docs từng ghi | Trang gốc | Bài phù hợp |
|---|---|---|---|
| Quota: phương án unique constraint `(actor, campaign, day)` và advisory lock theo actor bị loại | Unique chỉ dùng được khi quota = 1; advisory lock đúng nhưng khó quan sát | `voting-service/quota.mdx` | 3 |
| Ranking: loại phương án Redis-only với Lua dedup (`SADD event_id` + `ZINCRBY`) | Set dedup phình vô hạn, khó rebuild và kiểm chứng | `voting-service/ranking.mdx` | 10 |
| `SessionTimeout(15s)` | Chaos drill: member `kill -9` giữ partition 45 giây | `voting-service/platform.mdx` | 6 hoặc 13 |
| Fake ở ranh giới network thay cho Toxiproxy | Mô phỏng timeout và lỗi chính xác, deterministic | `testing/strategy.mdx` | bài mới về testing |
