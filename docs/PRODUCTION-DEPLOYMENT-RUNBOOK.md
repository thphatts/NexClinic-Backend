# NexClinic — Tổng kết phiên làm việc và sổ tay triển khai production

**Ngày tổng hợp:** 17/11/2026 — múi giờ người vận hành: Asia/Ho_Chi_Minh. Log EC2/GitHub có thể dùng UTC; log Spring Boot dùng UTC+7.

Tài liệu tổng hợp các yêu cầu nghiệp vụ, thay đổi FE/BE, quá trình thiết lập CI/CD, sự cố và cách khắc phục từ đầu phiên đến khi website hoạt động qua HTTPS. Đây là bản tổng hợp có đối chiếu source, lịch sử Git, log đã cung cấp và một số kiểm tra trực tiếp trên EC2; không phải bản chép nguyên văn hội thoại.

**Quy ước:** “đã xác minh” nghĩa là có kết quả kiểm tra cụ thể trong phiên. “Đã triển khai trong source” không đồng nghĩa đã kiểm thử đầy đủ mọi nghiệp vụ trên production. “Chưa xác minh” được ghi rõ, không xem là đã hoàn tất.

Không chứa private key, mật khẩu, JWT secret, token DuckDNS hoặc dữ liệu định danh bệnh nhân. Các biến `...` trong ví dụ phải thay bằng cấu hình hợp lệ, không sao chép làm giá trị production.

## Mục lục

1. [Trạng thái cuối phiên](#1-trạng-thái-cuối-phiên)
2. [Các thay đổi nghiệp vụ và giao diện](#2-các-thay-đổi-nghiệp-vụ-và-giao-diện)
3. [Kiến trúc Person–Visit–Encounter–Concept–Obs](#3-kiến-trúc-personvisitencounterconceptobs)
4. [Luồng kiểm thử nghiệp vụ](#4-luồng-kiểm-thử-nghiệp-vụ)
5. [Kiến trúc triển khai thực tế](#5-kiến-trúc-triển-khai-thực-tế)
6. [Cấu hình và secrets](#6-cấu-hình-và-secrets)
7. [Pipeline backend](#7-pipeline-backend)
8. [Pipeline frontend](#8-pipeline-frontend)
9. [Các lỗi đã gặp và cách xử lý](#9-các-lỗi-đã-gặp-và-cách-xử-lý)
10. [Chuyển proxy và bảo toàn dữ liệu](#10-chuyển-proxy-và-bảo-toàn-dữ-liệu)
11. [DuckDNS, HTTPS và gia hạn](#11-duckdns-https-và-gia-hạn)
12. [Quy trình release thường ngày](#12-quy-trình-release-thường-ngày)
13. [Chẩn đoán, backup và rollback](#13-chẩn-đoán-backup-và-rollback)
14. [Commit, kiểm chứng và việc còn lại](#14-commit-kiểm-chứng-và-việc-còn-lại)

## 1. Trạng thái cuối phiên

| Thành phần | Trạng thái đã quan sát |
| --- | --- |
| Website | `https://nexclinic.duckdns.org/` trả HTTP 200 |
| DNS | `nexclinic.duckdns.org` trỏ IPv4 `54.169.250.206` |
| HTTP | Redirect 301 sang HTTPS |
| TLS | Chứng chỉ hợp lệ cho `nexclinic.duckdns.org`; đã bắt tay TLS 1.2 thành công, cấu hình cho phép TLS 1.2/1.3 |
| Hạn chứng chỉ | 15/02/2027 lúc 07:09:46 UTC tại thời điểm kiểm tra |
| Backend public | `/actuator/health` trả `200`, `{"status":"UP"}` |
| API thử | `/api/v1/doctors?page_no=1&page_size=1` trả `200` |
| Frontend | Container mới lấy image GHCR, `healthy`, lần kiểm tra deploy có `RestartCount=0` |
| FE revision đang phục vụ | `bc4cfbe4368653f0194a84ed81950e9a1e9bc78e`, đọc qua `/release.txt` |
| FE image đã deploy | `ghcr.io/thphatts/nexclinic-fontend@sha256:acaa1780eb0562bd829daa7f9b5e2d81791ba58d17d34a9c65da229a11c92f1a` |
| BE image quan sát trên EC2 | Digest bắt đầu `4030c679f1d4`, container `nexclinic-app-1` healthy; không dùng giá trị rút gọn này để rollback |
| Backend URLs trong `.env` | `FRONTEND_URL` và `VNPAY_RETURN_URL` đã dùng HTTPS DuckDNS |
| Gia hạn TLS | Có `/etc/cron.d/nexclinic-certbot` gọi Docker Certbot mỗi ngày 03:17 UTC; chưa có kết quả dry-run được ghi nhận trong phiên |
| Stack cũ | Backend, PostgreSQL và Redis cũ **vẫn đang chạy**; chưa xóa container hoặc volume |
| Dữ liệu | Đã dump cả hai database trên EC2; chưa xác nhận sao lưu ra ngoài EC2 hoặc diễn tập restore |

Các kết quả là ảnh chụp trạng thái ngày tổng hợp, không phải cam kết website sẽ luôn hoạt động. Health `UP` không chứng minh toàn bộ tính năng, tài khoản, phân quyền hay thanh toán đã đúng.

## 2. Các thay đổi nghiệp vụ và giao diện

### 2.1. Lịch hẹn và cập nhật trạng thái

Yêu cầu ban đầu: bác sĩ không xác nhận/cập nhật lịch hẹn được dù API backend đã được kiểm tra bằng API client. Hợp đồng ban đầu gồm `PENDING`, `CONFIRMED`, `COMPLETED`, `CANCELLED`.

```http
PATCH /api/v1/appointments/7/status?status=CONFIRMED
```

Cách gọi FE hiện có trong `fe/src/services/appointmentService.ts`:

```ts
apiClient.patch(`/appointments/${id}/status`, null, {
  params: { status, notes },
});
```

- Dùng API client chung; `status` và `notes` là query parameters, không phải JSON body.
- API client dùng token đăng nhập hiện có; response `result` được lấy theo quy ước service.
- Trạng thái trong bảng mở popup cập nhật; không phụ thuộc nút xác nhận nằm ở cột thao tác.
- Có danh sách ID đang cập nhật để khóa thao tác lặp; response thành công được merge vào appointment tương ứng trong React state.
- Lỗi mutation được đưa tới thông báo người dùng; đóng popup sau khi cập nhật thành công.
- Bỏ cột thao tác theo yêu cầu; quyền xóa thuộc admin theo nghiệp vụ, không đưa trở lại một nút xóa chung cho mọi vai trò.
- Modal dùng trạng thái mở rõ ràng và các nút có `type="button"`; cần thử lại cả dòng đầu bảng vì đây từng là triệu chứng được người dùng báo.

Ở giai đoạn Visit, hợp đồng được mở rộng thêm `CHECKED_IN`. Đây là thay đổi sau yêu cầu ban đầu, không được dùng enum bốn trạng thái cũ để mô tả toàn hệ thống hiện tại.

Các file trọng tâm đã đối chiếu: `appointments/page.tsx`, `appointmentService.ts`, `BookingDialog.tsx`, `AppointmentUpdates.tsx`, `Modal.tsx`, shared API types. Không gán toàn bộ lỗi ban đầu cho một nguyên nhân như “sai method” khi source cuối đã gọi PATCH đúng; vấn đề UI, trạng thái và quyền đã được xử lý qua nhiều lần chỉnh sửa.

### 2.2. Booking và quyền quản lý lịch bác sĩ

- Tài khoản bác sĩ không được cung cấp nút đặt lịch khám; booking dành cho bệnh nhân và nhân viên tiếp nhận theo quyền ứng dụng.
- Tại `/doctors/{id}`, admin hoặc bác sĩ chủ hồ sơ mới có nút quản lý ca trực. Xem hồ sơ bác sĩ khác không hiện nút thêm/xóa ca trực trái quyền.
- Mọi quyền ẩn/hiện FE cần được backend bảo vệ độc lập. Không xem việc ẩn nút là biện pháp phân quyền đủ.
- Tên role hiện có khác giữa một số đoạn FE (`ROLE_STAFF`) và các endpoint clinical (`RECEPTIONIST`/`ROLE_RECEPTIONIST`); cần kiểm thử với JWT và tài khoản thực tế, không suy ra tất cả staff/nurse đều được mọi endpoint chấp nhận.

### 2.3. Phí tư vấn và hồ sơ Person

- Phí bác sĩ được lấy từ `Doctor.consultationFee`; admin có giao diện sửa phí, không cần sửa code mỗi lần đổi phí.
- Một số form còn giá trị mặc định khi tạo bác sĩ. “Có mặc định” khác với “mọi phí đều hardcode”; cần điền/sửa giá trị trong hồ sơ.
- Phí bằng 0 trên lịch hẹn cần đối chiếu dữ liệu API và nơi lưu giá lịch hẹn. Không tự sửa giá lịch hẹn cũ theo phí bác sĩ mới khi chưa chốt quy tắc nghiệp vụ.
- Lỗi “Tài khoản bác sĩ phải dùng cùng hồ sơ Person; không thể đổi chủ thể hồ sơ” dẫn tới việc giữ liên kết Person khi sửa Doctor, thay vì vô tình đổi Person hoặc gán subject khác.

### 2.4. Chat và giao diện chung

- Điều chỉnh luồng danh sách chat để phân biệt ngữ cảnh admin và doctor; admin cần thấy hai tài khoản đang trao đổi.
- Bổ sung hiển thị hai người tham gia trong room/list và điều chỉnh API/UI quanh chat.
- Các thay đổi giao diện dùng shared components, thông báo và tiếng Việt, giữ kiến trúc Next.js App Router hiện có.
- Chưa có kiểm thử end-to-end bằng hai tài khoản thật qua HTTPS/WebSocket được ghi nhận sau cutover; cần thực hiện theo mục 4.

## 3. Kiến trúc Person–Visit–Encounter–Concept–Obs

### 3.1. Ý tưởng và thứ tự triển khai

Chuyển dần từ bệnh án phụ thuộc appointment sang luồng:

```text
Person → Patient profile → Appointment → Visit → Encounter → Obs
                                                 ↑           ↑
                                             Loại phiên   Concept/Answer
```

- **Person:** con người và thông tin chung; User/Doctor/Patient liên kết tới cùng định danh.
- **Patient:** hồ sơ bệnh nhân của Person, gồm thông tin y tế phù hợp.
- **Visit:** lượt khám; tập hợp các phiên và kết quả trong một lần đến phòng khám.
- **Encounter:** phiên cụ thể như đo sinh hiệu, khám lâm sàng, kết quả xét nghiệm.
- **Concept:** định nghĩa trường lâm sàng, kiểu dữ liệu, đơn vị, validation và lựa chọn.
- **Obs:** giá trị ghi nhận của một Concept trong ngữ cảnh phiên khám.

Thứ tự đã thống nhất: Person/intake → Visit/Encounter và cầu nối Appointment → dictionary/form động → lịch sử và biểu đồ. Auth context switcher nhiều hồ sơ **chưa triển khai** vì cần availableProfiles/JWT/endpoint đổi phiên tương ứng từ backend.

### 3.2. Tiếp nhận và check-in

Các endpoint/source đã có:

| API | Vai trò |
| --- | --- |
| `GET /api/v1/persons/search?keyword=...` | Tìm Person chính xác theo CCCD/SĐT, trả profiles để biết đã có Patient/Doctor/User |
| `POST /api/v1/persons/{personId}/patient-profile` | Tạo Patient trên Person có sẵn; trùng profile trả conflict |
| `POST /api/v1/patients` | Luồng tạo hồ sơ bệnh nhân mới hiện có |
| `POST /api/v1/visits` | Check-in lịch hẹn, mở lượt khám |
| `GET /api/v1/visits/active` | Hàng đợi lượt đang mở |
| `POST /api/v1/visits/{visitId}/encounters` | Lưu phiên và observations |
| `PATCH /api/v1/visits/{visitId}/close` | Đóng lượt khám |

Điều chỉnh quan trọng sau phản hồi của người dùng: **tìm thấy Patient không có nghĩa được mở Visit ngay**. FE tải lịch hẹn phù hợp hôm nay và buộc chọn lịch; BE kiểm tra appointment tồn tại, đúng bệnh nhân, đúng ngày, trạng thái phù hợp, chưa check-in và không có lượt đang mở. Thành công cập nhật lịch sang `CHECKED_IN`, Visit sang `IN_PROGRESS`.

Thiết kế ban đầu từng đề xuất appointmentId nullable cho bệnh nhân vãng lai. Source đang dùng trong phiên đã yêu cầu lịch hẹn để đáp ứng nghiệp vụ mới; không hướng dẫn check-in vãng lai như một tính năng đã hoàn tất.

### 3.3. Sinh hiệu, form động và lịch sử

**Sinh hiệu** là các chỉ số phản ánh tình trạng cơ thể, thường gồm mạch, nhiệt độ, nhịp thở, huyết áp, SpO₂; cân nặng/chiều cao có thể được ghi cùng phần tiếp nhận.

Form động đã có factory theo datatype `NUMERIC`, `TEXT`, `CODED`, `DATETIME`, `BOOLEAN`; dữ liệu gửi dùng `conceptId` và đúng trường giá trị. Serializer ép các trường không dùng về `null`, giữ được số 0 và boolean false. Backend kiểm tra datatype và value được cung cấp, các ràng buộc/answer theo implementation.

Dictionary được cache bằng TanStack Query trên RAM; cache clinical được xóa khi logout. Hàng đợi/lịch sử được refetch hoặc invalidated sau mutation. Không lưu bệnh án vào localStorage để thay thế cache query.

Lịch sử nhóm Visit → Encounter → Obs; numeric observations có luồng xem biểu đồ theo concept. AI auto-fill được nêu trong hướng thiết kế nhưng không xác minh đã hoàn tất trên form động. Không ghi đây là tính năng đã nghiệm thu.

### 3.4. Những giới hạn nghiệp vụ cần ghi nhớ

- Không mặc định mọi đặc tả giai đoạn 1–4 đã được thực hiện nguyên vẹn: một số logic còn ở controller và đường medical-record cũ vẫn tồn tại.
- Source encounter hiện có kiểm tra role nhưng không trùng hoàn toàn ma trận Nurse/Receptionist ban đầu; cần test cấp controller lẫn logic bên trong. Không tuyên bố NURSE đã truy cập được chỉ vì có nhánh kiểm tra role NURSE ở bên trong.
- Không xác minh đóng Visit đã bắt buộc “thanh toán đủ” trên backend. Không xem câu chuyện UX check-out sau thanh toán là một ràng buộc backend đã kiểm thử.
- Log production có lỗi khởi tạo knowledge index: `Person.names ... no Session`. Lỗi được bắt nên ứng dụng vẫn start, nhưng indexing lần đó thất bại; chưa sửa lỗi này trong công việc deploy.

## 4. Luồng kiểm thử nghiệp vụ

Bảng dưới là quy trình kiểm thử cần chạy sau mỗi lần thay đổi hợp đồng hoặc release lớn; đây không phải danh sách tính năng đã được thử hết trên production.

| Bước | Thao tác | Kết quả cần kiểm tra |
| --- | --- | --- |
| 1 | Đăng ký/đăng nhập patient | Hồ sơ đúng Person, token/cookie không lẫn user khác |
| 2 | Patient hoặc nhân viên đặt lịch | Chọn bác sĩ, ngày, giờ hợp lệ; phí hiển thị đúng hợp đồng |
| 3 | Doctor mở lịch hẹn và popup trạng thái | PATCH có query `status`, Bearer token, UI cập nhật từ response; thử dòng đầu bảng |
| 4 | Doctor xác nhận PENDING | Sang CONFIRMED, không gửi lặp khi đang loading; thử lỗi mạng/quyền và kiểm tra thông báo |
| 5 | Lễ tân tìm SĐT/CCCD | Person có Patient, chưa có Patient, và không có Person đều rẽ nhánh đúng |
| 6 | Check-in | Buộc chọn lịch đúng bệnh nhân/hôm nay; từ chối sai patient, sai ngày, lịch đã hủy hoặc đã check-in |
| 7 | Ghi sinh hiệu | Form theo dictionary, validation numeric/code/boolean; bác sĩ thấy dữ liệu đã lưu |
| 8 | Khám lâm sàng | Doctor tạo CONSULTATION; role không được phép phải bị backend từ chối |
| 9 | Đơn thuốc/y lệnh và thanh toán | Đúng bệnh nhân/lượt; kiểm tra callback/return VNPay theo API thực tế; không tự coi redirect là thanh toán thành công |
| 10 | Đóng lượt | Trạng thái/lịch sử đúng; lượt đã đóng không chỉnh được; kiểm tra quy tắc thanh toán nếu BE có hỗ trợ |
| 11 | Lịch sử/biểu đồ | Đúng concept, đơn vị, thứ tự thời gian, không lẫn bệnh nhân |
| 12 | Doctor và admin chat với room tương ứng | Hiển thị đủ hai người, quyền xem đúng, `/ws` qua HTTPS hoạt động |
| 13 | Logout rồi login account khác | Query cache được xóa, không còn dữ liệu clinical của phiên trước |
| 14 | Sửa phí/sửa doctor/ca trực | Admin đổi được phí; không đổi Person; doctor không sửa lịch người khác |

## 5. Kiến trúc triển khai thực tế

Hai Git repository trong workspace:

- Backend: `https://github.com/thphatts/NexClinic-Backend` — thư mục `be/`.
- Frontend: `https://github.com/thphatts/NexClinic-Fontend` — thư mục `fe/` (tên repo giữ nguyên cách viết `Fontend`).

```mermaid
flowchart LR
    Browser[Trình duyệt HTTPS] --> DNS[nexclinic.duckdns.org]
    DNS --> Proxy[Nginx Docker :443]
    Proxy -->|/| FE[frontend:3000\nGHCR image]
    Proxy -->|/api/, /ws, health| BE[app:8080\nGHCR image]
    BE --> PG[postgres_db\npgvector PostgreSQL 14]
    BE --> Redis[Redis 7]
    Actions[GitHub Actions] --> GHCR[GHCR\nimage theo digest]
    GHCR --> FE
    GHCR --> BE
```

| Thành phần | Project/network/đường dẫn |
| --- | --- |
| Frontend + proxy | Compose project `clinic-portal-deploy`, `/home/ubuntu/clinic-portal-deploy/` |
| Backend mới | Compose project `nexclinic`, `/opt/nexclinic/docker-compose.ec2.yml` |
| FE network | `clinic-portal-deploy_default` |
| BE network | `nexclinic_clinic_internal`; tên này không có nghĩa Docker `internal: true` được bật |
| Proxy network | Tham gia cả hai network trên |
| Port backend host | `127.0.0.1:8080`, không mở ra Internet |
| Port public | 80 redirect/challenge, 443 TLS |
| Health backend | Trên host `http://127.0.0.1:8080/actuator/health`; public `https://nexclinic.duckdns.org/actuator/health` |

**127.0.0.1 trong container proxy là chính proxy**, không phải EC2 host. Vì thế proxy Docker dùng `app:8080` trên network chung, không dùng `127.0.0.1:8080` để trỏ backend.

Render và Vercel là các deployment riêng. CI xanh trên GitHub hoặc Vercel deploy xong không tự cập nhật Docker frontend cũ trên EC2. Render có thể còn auto-deploy nếu dịch vụ vẫn kết nối repo; phiên này không xác minh đã tắt Render hoặc điều tra được log build Render chi tiết.

## 6. Cấu hình và secrets

### 6.1. GitHub environment `production`

Mỗi repo BE và FE cần riêng bốn secrets, hoặc organization secret đã cấp quyền đúng repo:

| Secret | Giá trị/cách lấy |
| --- | --- |
| `EC2_HOST` | `54.169.250.206` hoặc hostname SSH; không có `http://`, path hay `:22` |
| `EC2_USER` | `ubuntu` với AMI hiện tại |
| `EC2_SSH_PRIVATE_KEY` | Private key deploy nhiều dòng khớp authorized_keys; không gửi lên chat |
| `EC2_KNOWN_HOSTS` | Dòng gồm hostname/IP và public SSH host key thật đã xác minh |

Hai loại key khác nhau:

- **Private login key:** dùng để chứng minh bạn có quyền SSH vào user EC2.
- **Public host key:** dùng để chứng minh server đúng là EC2 bạn tin cậy; lưu trong known_hosts.

Lấy public host key/fingerprint từ phiên quản trị tin cậy:

```bash
sudo cat /etc/ssh/ssh_host_ed25519_key.pub
sudo ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub
```

Dạng known_hosts:

```text
54.169.250.206 ssh-ed25519 PUBLIC_KEY_BASE64
```

Giữ `StrictHostKeyChecking=yes`. Không khắc phục timeout bằng bỏ host-key check. GitHub runner phải đi được tới SSH 22; rule “My IP” chỉ cho máy người vận hành. Việc mở `0.0.0.0/0` từng dùng để chẩn đoán; nên chuyển sang mạng quản trị/runner có IP cố định/VPN theo phương án vận hành, không giả định việc thu hẹp rule đã hoàn tất.

### 6.2. Biến backend trên EC2

File `/opt/nexclinic/.env` tồn tại độc lập với secrets GitHub, quyền root `0600`. Workflow không tự điền mật khẩu vào file này.

```dotenv
POSTGRES_DB=...
POSTGRES_USER=...
POSTGRES_PASSWORD=...
JWT_SECRET=...
JWT_EXPIRATION_MS=86400000
FRONTEND_URL=https://nexclinic.duckdns.org
APP_PORT=8080
ENABLE_SWAGGER=false
GEMINI_API_KEY=
VNPAY_TMN_CODE=...
VNPAY_SECRET_KEY=...
VNPAY_PAY_URL=https://sandbox.vnpayment.vn/paymentv2/vpcpay.html
VNPAY_RETURN_URL=https://nexclinic.duckdns.org/api/v1/payments/vnpay-return
```

VNPay URL sandbox chỉ phù hợp tài khoản sandbox; không dùng làm production payment URL khi nhà cung cấp yêu cầu môi trường khác. Các giá trị thật không được lưu vào tài liệu.

| Tên từng điền sai | Tên Compose cần |
| --- | --- |
| `DB_NAME` | `POSTGRES_DB` |
| `DB_USERNAME` | `POSTGRES_USER` |
| `DB_PASSWORD` | `POSTGRES_PASSWORD` |

Compose dùng POSTGRES_* để tạo database và map DB_USERNAME/DB_PASSWORD vào app; datasource URL đã dùng service `postgres_db:5432`. Không cần tự điền DB_HOST/DB_PORT trong file deploy mới. Không đổi mật khẩu PostgreSQL bừa khi volume đã khởi tạo.

JWT secret `4` không phù hợp nếu đó là giá trị thật. Sinh secret Base64 một lần:

```bash
openssl rand -base64 48
```

Thay JWT secret có thể làm token cũ không hợp lệ; không thay ngẫu nhiên mỗi lần deploy. `GEMINI_API_KEY` thiếu dấu `=` là sai dạng khai báo key=value thông thường.

### 6.3. Các file release

| File | Nội dung/chức năng |
| --- | --- |
| `/opt/nexclinic/.env` | Cấu hình và credentials BE |
| `/opt/nexclinic/release.env` | `IMAGE=ghcr.io/...@sha256:...` của BE |
| `/home/ubuntu/clinic-portal-deploy/.env` | Biến Compose stack cũ/proxy/FE; từng chứa API IP cũ |
| `/opt/nexclinic/frontend-release.env` | `FRONTEND_IMAGE=...` khi rollout FE thành công |
| `/opt/nexclinic/frontend.compose.yml` | Override dùng image FE GHCR |

Kiểm tra cấu hình BE mà không in secrets:

```bash
sudo docker compose --project-name nexclinic \
  --env-file /opt/nexclinic/.env \
  --env-file /opt/nexclinic/release.env \
  -f /opt/nexclinic/docker-compose.ec2.yml config --quiet
```

`release.env` có thể chưa tồn tại trước lần script đầu tiên chạy. Không tạo file bằng một digest tự nghĩ ra để bỏ lỗi. Không `source` file env hoặc chạy `config --environment` ra log công khai vì có thể lộ giá trị.

## 7. Pipeline backend

File chính: `be/.github/workflows/backend-ci.yml`.

| Job | Kiểm tra/thao tác |
| --- | --- |
| `pipeline-checks` | actionlint, Bash/ShellCheck, test rollback/publish, bảo vệ migration đã áp dụng |
| `source-validation` | Maven validate/compile, whitespace/conflict markers |
| `tests` | JUnit/Mockito/security tests với PostgreSQL pgvector và Redis |
| `package` | JAR artifact sau test |
| `container-smoke` | Runtime image, migration trên DB rỗng, health/auth routes, restart cùng DB |
| `image-scan` | Trivy quét image đã test; chặn HIGH/CRITICAL có bản vá theo flags hiện tại |
| `codeql` | Phân tích Java security |
| `publish` | Push image đã test lên GHCR và xuất full repository digest |
| `deploy` | SSH, upload file, pull image, Compose wait healthy, rollback khi lỗi |

JDK 25 tương ứng runtime Java 25. Spring Boot được nâng lên 3.5.16 trong phần xử lý vulnerability; các dependency BOM PostgreSQL/Netty/Tomcat/Jackson cũng được cập nhật ở commit security. Không sửa migration đã apply để “làm CI xanh”.

Backend publish/deploy chỉ tự chạy khi event là `push` vào `main`. Chạy backend `workflow_dispatch` theo cấu hình đang đọc chỉ kiểm tra, không tự deploy nhánh bất kỳ. Khi PR/branch khác xanh nhưng publish/deploy **skipped** là có chủ đích. Job phụ thuộc test/scan/publish thất bại cũng bị skipped.

GHCR publish dùng `GITHUB_TOKEN packages:write`. BE deploy cần quyền pull registry của user thực thi trên server; script chạy qua sudo nên credential Docker thường nằm ở root. Với package private, đăng nhập bằng token read-only theo phương án cấp quyền phù hợp; không đặt token trong command argument.

```bash
sudo docker login ghcr.io -u YOUR_GITHUB_USER
```

Script BE dùng lock chống chạy đồng thời cùng script; rollback khôi phục image trước nếu có. Thời gian chờ Compose hiện là 180 giây, trong khi từng có startup mất 245 giây lúc thiếu RAM. Đây là giới hạn cần theo dõi, chưa xác minh đã tăng timeout.

## 8. Pipeline frontend

File chính: `fe/.github/workflows/frontend-ci.yml`.

```text
Lint + TypeScript + test script
          ↓
Build Docker Linux amd64 trên GitHub
          ↓
Smoke runtime: /, /login, /register, JS/CSS, user nextjs, release SHA
          ↓
Lưu image artifact → GHCR push → full digest
          ↓
SSH EC2 → pull → thay riêng frontend → health
          ↓
nginx -t → reload → kiểm tra frontend/release qua proxy
          ↓
Thành công: ghi frontend-release.env; lỗi: rollback image trước
```

- Node 22, Next.js 16.4.6, standalone; không copy toàn bộ dev dependencies vào runtime.
- Image thử khoảng 86 MB theo Docker `.Size`; image FE cũ trên EC2 khoảng 1.31 GB theo `docker image ls`. Hai giá trị chỉ mang tính so sánh, có thể khác cách tính/layer.
- Frontend dùng `NEXT_PUBLIC_API_BASE_URL=/api/v1` **lúc build**. Hook SockJS resolve URL tương đối về origin trước khi tạo kết nối `/ws`.
- Không cần build lại chỉ để đổi từ IP sang DuckDNS hoặc HTTP sang HTTPS, miễn backend/API nằm cùng origin proxy.
- `public/release.txt` được tạo từ Git SHA lúc build; label image cũng chứa revision, script so sánh revision qua proxy.
- FE `workflow_dispatch` được phép publish/deploy ref được chọn sau các gate; push main tự deploy; PR/non-main push kiểm tra nhưng không deploy. Chính sách environment có thể giới hạn thêm ref.
- Các SSH secrets FE đã được cấu hình riêng trong phiên; không sao chép được chỉ bằng việc đã có secrets ở BE.
- FE dùng token của job `packages:read`, truyền qua SSH stdin, đăng nhập registry bằng Docker config tạm và xóa config khi xong; không thay credentials root hiện có.
- Có lock FE; lock này riêng BE, nên chưa có khóa chung giữa workflow hai repo khi reload proxy/cutover.
- Các file server `compose.yaml`, `compose.override.yaml`, `compose.proxy-network.yaml` và image override phải được giữ khi thao tác thủ công. Script FE không tạo lại proxy nên không tháo mounts TLS trong release bình thường.
- Script FE kiểm tra qua HTTP nội bộ proxy; sau TLS HTTP redirect 301, kiểm tra public HTTPS/revision bên ngoài vẫn cần. Không xem check nội bộ thay thế hoàn toàn xác minh TLS.

## 9. Các lỗi đã gặp và cách xử lý

### 9.1. CI, GHCR và SSH

| Triệu chứng/log | Nguyên nhân/xác minh | Cách sửa/kết quả |
| --- | --- | --- |
| Không tìm được `trivy-action@0.28.0` | Action ref không resolve được | Ghim ref đã xác minh; sau đó bỏ dependency composite khi gặp lỗi nested action |
| Không tìm được `setup-trivy@v0.2.1` | Nested action của Trivy tiếp tục lỗi version | Cài trực tiếp Trivy CLI 0.76.2 và kiểm checksum SHA-256 |
| Trivy exit code 1 sau khi tải DB | Log chưa hiển thị findings rõ; scan có gate vulnerability | Dùng `tee trivy-image.txt`, giữ pipefail, upload report, nâng dependency theo findings; không bỏ scanner/continue-on-error |
| Publish/deploy `was skipped` | Branch/event không thỏa `push main`, hoặc dependency job lỗi | Mở đúng run/event/branch và job upstream; không sửa điều kiện để PR tự deploy production |
| SCP `Could not resolve hostname`, EC2_HOST/USER trống | Secrets chưa được cấp ở đúng environment/repo | Bổ sung secrets, kiểm tra non-empty trước SSH |
| SSH `Connection timed out` | Chưa kết nối TCP 22; SSH server đang active/listen và UFW inactive | Kiểm tra public IP, SG đúng instance, NACL/route, nguồn runner. Sau đó TCP SSH và upload thành công |
| `ssh-keyscan` không có output | Đường mạng đến SSH bị timeout | Lấy host public key qua phiên quản trị tin cậy; không lấy private PEM làm known_hosts |
| Log secrets hiện `***` | GitHub masking bình thường | Không coi đây là dấu hiệu secrets rỗng; dùng bước validate và lỗi thật |
| `Invalid image digest`, IMAGE=`nexclinic-backend@sha256:...` | `.RepoDigests[0]` chọn local alias | Lọc theo repository GHCR vừa push, validate full `ghcr.io/owner/repo@sha256:<64 hex>`; thêm regression tests |
| Publish FE đầu tiên exit 1, deploy skipped | Lỗi ở bước publish gộp; không tải được log API chi tiết (401) | Tách login/load-tag/push/export digest thành các step; run sau thành công. Không khẳng định nguyên nhân cụ thể bên trong lần fail đầu |
| Bấm rerun vẫn dùng code workflow cũ | Rerun cùng run/commit không tự lấy workflow đã sửa ở commit mới | Merge/push hoặc dispatch ref có bản sửa; kiểm tra SHA |
| Dán cả prompt terminal và output, `command not found` | Sao chép `ubuntu@...$` và output thành lệnh | Chỉ dán nội dung code block, không dán prompt/kết quả |

### 9.2. Nginx, network và health

| Triệu chứng/log | Nguyên nhân/xác minh | Cách sửa/kết quả |
| --- | --- | --- |
| `nginx.service ... inactive`, không reload được | Host Nginx không hoạt động | Kiểm tra systemd và port owner trước khi enable |
| `bind() ... :80 Address already in use` | `docker-proxy` của proxy container đã giữ 80 | Dùng Nginx Docker; không chạy host Nginx song song cùng port |
| Health public ra HTML Next.js 404 | `/actuator/health` rơi vào frontend location `/` | Thêm exact health location proxy sang backend |
| Direct old backend health 404 nhưng doctors 200 | Image cũ không phục vụ health như image mới | Expose health trong bản mới; route tới container mới. Không kết luận mọi 404 là app down |
| Health qua host `127.0.0.1:8080` refused ở stack cũ | Container backend cũ chỉ expose nội bộ, không publish host8080 | Gọi từ proxy trong network hoặc host port của app mới |
| YAML `services.proxy.networks... external/name not allowed` | External network definition đặt sai cấp | `services.proxy.networks` chỉ gắn network; `networks` ngoài cùng mới có `external/name` |
| YAML `services.nexclinic_backend.external false schema` | Network bị đặt dưới `services` như service | Đưa khai báo xuống `networks:` root |
| `wget: bad address app:8080` | Backend có alias app nhưng proxy chỉ trên default network | Dùng config JSON và inspect xác minh; thêm external network override, recreate riêng proxy |
| Tạo override báo `cannot overwrite existing file` | File đã tồn tại, `set -C` bảo vệ không ghi đè | Không ghi đè; tạo `compose.proxy-network.yaml`, dùng đủ `-f` |
| `nginx -t` xanh nhưng health vẫn 404 | Test cú pháp không reload cấu hình đang chạy | Reload Nginx sau `nginx -t`; kiểm tra config mount thật, direct app và public tách biệt |
| Website 502 qua IP lẫn DuckDNS | DNS đúng; lỗi ở upstream/routing cần kiểm tra | Xem logs proxy/FE, network, DNS Docker, reload sau đổi container. Sau chỉnh route, public đã 200; không quy lỗi cho DuckDNS |
| Backend mới healthy nhưng website cũ | Hai stack riêng, proxy vẫn `backend:8080` | Chuyển API/WS/health sang `app:8080`, giữ FE `frontend:3000` |

### 9.3. Environment, giao diện cũ và tài nguyên

| Triệu chứng/log | Nguyên nhân/xác minh | Cách sửa/kết quả |
| --- | --- | --- |
| `required variable FRONTEND_URL/POSTGRES_*/VNPAY_* missing` | `.env` server thiếu key hoặc dùng DB_* sai cấp | Sửa `/opt/nexclinic/.env` theo template; chạy `config --quiet`; thêm preflight script |
| Không có `/opt/nexclinic/release.env` | Script chưa tới bước khởi tạo release hoặc chưa deploy lần đầu | Không xem đây là mất dữ liệu; dùng đúng release/script, không tự bịa image |
| Vercel có UI mới nhưng EC2 cũ | Hai deployment khác nhau; CI FE cũ chỉ lint/type/build | Tạo pipeline publish/deploy FE EC2 riêng |
| FE EC2 commit `24c1adf`, container tạo 30/10 | Source và local image chưa cập nhật | Pull main lấy source mới nhưng không giải quyết thiếu RAM; chuyển sang image build ở runner |
| API URL FE vẫn `http://47.129.159.117/api/v1` | Build args stack cũ trỏ IP cũ | Image CI dùng same-origin `/api/v1`, chat `/ws` |
| Build FE 1.898 giây, SSH timeout | 908 MiB RAM, swap 944/1024 MiB, `wa` 79–98%, kernel OOM kill Java | Dừng build, kiểm tra app hồi phục; build ở GitHub Actions. Không tăng heap để “tạo thêm RAM” |
| Backend `health: starting`, curl reset | App đang startup rất chậm sau restart, không có Tomcat ready | Log sau đó `Started ... 245.391 seconds`; curl lại UP. `OOMKilled=false` hiện tại không phủ nhận OOM trước đó |
| Redis repository INFO dài | Spring Data nhiều module kiểm tra store assignment | Không coi các INFO là lỗi Redis; app tiếp tục start |
| KnowledgeIndex `Person.names no Session` | Lazy collection truy cập ngoài session khi indexing | Đã ghi nhận; chưa sửa ở deploy; app catch lỗi nhưng AI index có thể thiếu |

## 10. Chuyển proxy và bảo toàn dữ liệu

### 10.1. Dữ liệu đã kiểm tra

Ban đầu dùng `pg_stat_user_tables.n_live_tup`, nhưng DB cũ có thống kê 0 không chính xác. Đếm thực bằng `count(*)` cho cả hai DB cho kết quả tại thời điểm trước cutover:

| Bảng | DB cũ | DB mới |
| --- | ---: | ---: |
| users | 0 | 0 |
| patients | 5 | 5 |
| appointments | 5 | 5 |
| payments | 0 | 0 |
| visits | 0 | 0 |

**Cùng số lượng không chứng minh cùng nội dung**; không có merge/restore dữ liệu được thực hiện chỉ từ phép đếm. Từ lúc proxy chuyển sang app mới, các ghi dữ liệu mới đi vào database mới và không tự đồng bộ DB cũ.

Backup custom-format đã tạo bằng `pg_dump -Fc`, thư mục `/opt/nexclinic-backup-XXXXXXXX`, mode root-only. File cũ khoảng 86 KiB, mới 96 KiB tại lần dump. Tên hậu tố thư mục là ngẫu nhiên; dùng đúng đường dẫn được lệnh trả về, không sao chép placeholder.

### 10.2. Network cấu hình đúng

File `compose.proxy-network.yaml`:

```yaml
services:
  proxy:
    networks:
      default: {}
      nexclinic_backend: {}

networks:
  nexclinic_backend:
    external: true
    name: nexclinic_clinic_internal
```

Thao tác lúc đó:

1. Sao lưu `compose.yaml`, `nginx.conf` thành `*.before-backend-switch`.
2. Ghép base + existing override + network override.
3. Xác minh effective config có cả hai network, không chỉ nhìn file đang mở trong nano.
4. Recreate riêng proxy với `--no-deps`.
5. Từ proxy gọi `http://app:8080/actuator/health` nhận UP.
6. Đổi ba upstream backend sang app, test/reload.
7. Kiểm tra host/proxy/public.

Network/IP container có thể đổi khi deploy. Không hardcode IP nội bộ container. Với cấu hình Nginx static upstream đang dùng, cần reload sau backend/FE được tạo lại để cập nhật địa chỉ; FE script đã reload, BE script hiện chưa tự làm bước này.

## 11. DuckDNS, HTTPS và gia hạn

### 11.1. Cấu hình hiện tại

DuckDNS đã trỏ `nexclinic.duckdns.org` về IPv4 EC2. Đăng ký DNS không tự cấp TLS, chuyển app hay đổi database. Public IP đổi thì DNS phải cập nhật theo; có thể dùng API DuckDNS với token được bảo vệ. Không đưa token vào tài liệu.

Các file/mount:

| Host EC2 | Trong proxy Docker |
| --- | --- |
| `/home/ubuntu/clinic-portal-deploy/nginx.conf` | `/etc/nginx/conf.d/default.conf` |
| `/opt/nexclinic/acme-webroot` | `/var/www/certbot` read-only |
| `/opt/nexclinic/letsencrypt` | `/etc/letsencrypt` read-only |

`compose.tls.yaml` hiện có:

```yaml
services:
  proxy:
    ports:
      - "443:443"
    volumes:
      - /opt/nexclinic/acme-webroot:/var/www/certbot:ro
      - /opt/nexclinic/letsencrypt:/etc/letsencrypt:ro
```

Nginx giữ HTTP ACME location `/.well-known/acme-challenge/`, redirect các đường còn lại sang HTTPS; HTTPS dùng fullchain/privkey trong `live/nexclinic.duckdns.org/`. `/api/`, `/ws`, health sang app; frontend sang frontend. Có forwarding `Host`, `X-Forwarded-For`, `X-Forwarded-Proto` và WebSocket upgrade headers. BE có `server.forward-headers-strategy=native`.

### 11.2. Quy trình đã dùng để cấp TLS

Không cần chạy lại khi chứng chỉ còn hợp lệ. Đây là hướng khôi phục tham khảo nếu tạo server mới:

1. DNS A đúng IP, inbound 80 và 443 thông suốt.
2. Tạo thư mục cert/webroot, bổ sung mounts/443 vào proxy.
3. HTTP challenge location hoạt động; thử file test qua domain.
4. Dùng Certbot `certonly --webroot`, email người quản trị, domain chính xác; người vận hành chấp nhận điều khoản theo lựa chọn của mình.
5. Sau khi cert được cấp mới thêm server 443, cấu hình cert paths, redirect HTTP.
6. `nginx -t` rồi reload; không bật cấu hình trỏ file cert chưa tồn tại.
7. Đổi FRONTEND_URL/VNPAY_RETURN_URL sang HTTPS, recreate riêng app để nhận env; reload proxy khi IP app đổi.
8. Kiểm tra HTTPS không dùng `-k`; thử auth/cookie/chat/payment.

Lệnh cấp lần đầu tham khảo, phải thay email và chỉ dùng sau khi HTTP challenge đã chạy:

```bash
sudo docker run --rm \
  -v /opt/nexclinic/letsencrypt:/etc/letsencrypt \
  -v /opt/nexclinic/acme-webroot:/var/www/certbot \
  certbot/certbot certonly --webroot --webroot-path /var/www/certbot \
  --cert-name nexclinic.duckdns.org --domain nexclinic.duckdns.org \
  --email YOUR_EMAIL --agree-tos --no-eff-email
```

Backend cookie refresh hiện `Secure=true`, `SameSite=None`; HTTPS cần cho browser nhận/gửi cookie đúng. Đổi domain không cần đổi các API URL trong source của image mới vì dùng same-origin. Chưa bật HSTS trong cấu hình đã kiểm tra.

### 11.3. Gia hạn đã được cài

**Đã xác minh:** `/etc/cron.d/nexclinic-certbot` có:

```cron
17 3 * * * root /usr/local/sbin/renew-nexclinic-cert >> /var/log/nexclinic-certbot.log 2>&1
```

Cron chạy 03:17 UTC, tức 10:17 Việt Nam nếu timezone host giữ UTC. Script thực tế:

```sh
#!/bin/sh
set -eu
docker run --rm \
  -v /opt/nexclinic/letsencrypt:/etc/letsencrypt \
  -v /opt/nexclinic/acme-webroot:/var/www/certbot \
  certbot/certbot renew --webroot --webroot-path /var/www/certbot --quiet
docker exec clinic-portal-deploy-proxy-1 nginx -t
docker exec clinic-portal-deploy-proxy-1 nginx -s reload
```

Host còn active `certbot.timer`, nhưng `/etc/letsencrypt/renewal/` host không có certificate config tại lần kiểm tra. Đây là thư mục khác với `/opt/nexclinic/letsencrypt/renewal` của Docker Certbot; không suy ra timer host đang gia hạn đúng chứng chỉ Docker. Không cài thêm cron trùng nếu file trên đã có.

**Chưa xác minh dry-run thành công.** Kiểm tra:

```bash
sudo docker run --rm \
  -v /opt/nexclinic/letsencrypt:/etc/letsencrypt \
  -v /opt/nexclinic/acme-webroot:/var/www/certbot \
  certbot/certbot renew --webroot --webroot-path /var/www/certbot --dry-run

sudo tail -n 100 /var/log/nexclinic-certbot.log
```

Tài liệu tham khảo: [DuckDNS API](https://www.duckdns.org/spec.jsp), [Let’s Encrypt HTTP-01](https://letsencrypt.org/docs/challenge-types/), [Certbot renewal](https://eff-certbot.readthedocs.io/en/stable/using.html), [Docker Compose merge](https://docs.docker.com/compose/how-tos/multiple-compose-files/merge/).

## 12. Quy trình release thường ngày

### 12.1. Backend

1. Sửa code trên nhánh phù hợp, test, commit theo tính năng.
2. Mở PR, xem test/scan/migration protection; không bỏ gate để deploy cho nhanh.
3. Merge main; theo dõi run event push main.
4. Publish image và deploy phải thành công; nếu rollback, job vẫn phải báo lỗi để người vận hành biết release thất bại.
5. Kiểm tra backend trên EC2 và reload proxy sau khi app sẵn sàng:

```bash
curl --max-time 15 -fsS http://127.0.0.1:8080/actuator/health
sudo docker exec clinic-portal-deploy-proxy-1 nginx -t && \
  sudo docker exec clinic-portal-deploy-proxy-1 nginx -s reload
curl --max-time 15 -fsS https://nexclinic.duckdns.org/actuator/health
```

6. Kiểm tra endpoint và role bị ảnh hưởng. Không dựa riêng vào health.

### 12.2. Frontend

1. Sửa FE, `npm run lint`, `npx tsc --noEmit`, build/test ở runner hoặc máy dev có tài nguyên.
2. Merge main; pipeline build image, smoke, publish, deploy tự chạy.
3. Nếu dispatch thủ công, chọn đúng ref/revision và tránh deploy đồng thời với main.
4. Mở `https://nexclinic.duckdns.org/release.txt` so với SHA của run đã deploy.
5. Kiểm tra trang chủ, asset, login, luồng vừa thay đổi, health/API.
6. Browser còn asset cũ thì hard reload, nhưng chỉ làm sau khi revision server đã xác nhận đúng.

```bash
curl --max-time 15 -fsS https://nexclinic.duckdns.org/release.txt
curl --max-time 15 -fsS https://nexclinic.duckdns.org/actuator/health
curl --max-time 15 -fsS \
  'https://nexclinic.duckdns.org/api/v1/doctors?page_no=1&page_size=1'
```

Main FE từng deploy SHA merge `e71b404a3efbb629dc22db2d8f88d5d04929c45b`; manual dispatch sau đó deploy branch SHA `bc4cfbe...`. Cả hai run xanh, nhưng **image đang chạy là run sau cùng**. Không so revision với main rồi kết luận deploy hỏng mà bỏ qua run dispatch mới hơn.

### 12.3. Tạo lại proxy sau khi đã có TLS và FE image

Trước khi recreate proxy, phải giữ đủ các file network/TLS và FE release, nếu không có thể mất 443 hoặc cấu hình network đã sửa.

```bash
cd /home/ubuntu/clinic-portal-deploy
sudo docker compose --project-name clinic-portal-deploy \
  --env-file .env --env-file /opt/nexclinic/frontend-release.env \
  -f compose.yaml -f compose.override.yaml -f compose.proxy-network.yaml \
  -f compose.tls.yaml -f /opt/nexclinic/frontend.compose.yml config --quiet
```

Chỉ khi config hợp lệ và backend/FE đang chạy:

```bash
sudo docker compose --project-name clinic-portal-deploy \
  --env-file .env --env-file /opt/nexclinic/frontend-release.env \
  -f compose.yaml -f compose.override.yaml -f compose.proxy-network.yaml \
  -f compose.tls.yaml -f /opt/nexclinic/frontend.compose.yml \
  up -d --no-deps --no-build --force-recreate proxy
```

Nếu chỉ sửa Nginx và mounts đang đúng, ưu tiên `nginx -t` rồi reload thay vì recreate. File bind mount có thể giữ inode cũ khi editor thay file atomically; nếu container không thấy nội dung mới phải đối chiếu mount/config, không reload mù.

## 13. Chẩn đoán, backup và rollback

### 13.1. Bộ lệnh kiểm tra nhanh

Chạy trên EC2, chỉ gửi phần đã che credentials/PII nếu log có thông tin nhạy cảm:

```bash
sudo docker ps -a --format 'table {{.Names}}\t{{.Status}}\t{{.Image}}'
free -h
vmstat 1 5
df -h /
sudo docker logs --tail=100 nexclinic-app-1
sudo docker logs --tail=60 clinic-portal-deploy-frontend-1
sudo docker logs --tail=50 clinic-portal-deploy-proxy-1
```

Network và upstream:

```bash
sudo docker inspect clinic-portal-deploy-proxy-1 nexclinic-app-1 \
  --format '{{.Name}}{{range $n, $v := .NetworkSettings.Networks}} Network={{$n}} Aliases={{json $v.Aliases}}{{end}}'
sudo docker exec clinic-portal-deploy-proxy-1 \
  wget -T 10 -qO- http://app:8080/actuator/health
sudo docker exec clinic-portal-deploy-proxy-1 \
  wget -T 10 -S -O /dev/null http://frontend:3000/
```

OOM và SSH:

```bash
sudo journalctl -k --since '1 hour ago' --no-pager | \
  grep -Ei 'out of memory|oom|killed process'
sudo systemctl status ssh --no-pager
sudo ss -ltnp 'sport = :22'
sudo ufw status verbose
```

Đọc vmstat: dòng đầu là thống kê từ boot; các mẫu sau mới thể hiện diễn biến gần hiện tại. Swap vẫn dùng sau khi build dừng chưa chắc còn thrashing; xem `si/so`, `wa`, blocked tasks. Trong sự cố đã có OOM log thật, không phải suy đoán từ RAM free thấp.

### 13.2. Backup database

Tạo dump không in mật khẩu; không chạy restore hoặc xóa volume theo phản xạ:

```bash
sudo bash <<'SH'
set -euo pipefail
umask 077
backup_dir=$(mktemp -d /opt/nexclinic-backup-XXXXXXXX)
for container in clinic-portal-deploy-postgres-1 nexclinic-postgres_db-1; do
  docker exec "$container" sh -c \
    'pg_dump -Fc -U "$POSTGRES_USER" "$POSTGRES_DB"' \
    > "$backup_dir/$container.dump"
done
ls -lh "$backup_dir"
SH
```

Cần đưa dump ra nơi lưu trữ riêng có kiểm soát và thử restore vào DB thử nghiệm trước khi cho phép xóa DB cũ. Tệp dump chứa dữ liệu y tế/tài khoản, không commit lên Git hay đưa vào artifact public.

### 13.3. Rollback

**Backend:**

```bash
sudo /opt/nexclinic/ec2-deploy.sh \
  ghcr.io/thphatts/nexclinic-backend@sha256:VERIFIED_64_HEX_DIGEST
```

Chỉ dùng digest bản đã biết, có quyền registry. Rollback image **không hoàn tác Flyway/data**. Nếu schema không tương thích, cần forward fix hoặc kế hoạch restore được đánh giá; không gọi `docker compose down -v`.

**Frontend:** script tự giữ local tag `nexclinic-frontend:rollback`, dùng `--no-build --pull never` để khôi phục khi rollout sau bước thay container thất bại. Sau khôi phục reload Nginx; job vẫn exit lỗi. File `frontend-release.env` chỉ cập nhật lúc thành công, vì thế cần đối chiếu runtime nếu có lỗi ghi release hoặc rollback.

Triển khai lại một digest FE đã biết:

```bash
sudo /opt/nexclinic/ec2-frontend-deploy.sh \
  ghcr.io/thphatts/nexclinic-fontend@sha256:VERIFIED_64_HEX_DIGEST
```

Chạy thủ công cần credential registry hợp lệ; workflow FE tự cấp token tạm khi chạy. Không xóa rollback tag/image trong lúc sự cố. Cả hai rollout có thể có downtime ngắn; chưa phải blue/green hoặc zero downtime.

## 14. Commit, kiểm chứng và việc còn lại

### 14.1. Dấu mốc Git

Các mã dùng để truy vết, không bắt buộc checkout lại từng mã khi deploy mới.

| Repo | Commit/nhánh | Nội dung |
| --- | --- | --- |
| BE | `b93e093`, `chore/websocket-nullability` | Nullability WebSocket config |
| BE | `7b51fc4`, `feat/person-patient-intake` | Person lookup và patient-profile intake |
| BE | `7d8211b`, `feat/visit-concept-workflow` | Appointment check-in, Visit/Encounter/Concept/history |
| BE | `baddb68`, nhánh sửa regression | Giữ Person identity và sửa clinical tests |
| BE | `7f27468`, `ci/backend-ec2` | Pipeline backend và deploy EC2 |
| BE | `4c4cc39`, `f15ffa1` | Sửa action Trivy, chuyển CLI checksum |
| BE | `13857d0`, `c66556c` | Hiện findings scan, nâng Boot/runtime dependencies |
| BE | `4575116`, `b799758`, `61d241b` | Health exposure, validate SSH secrets, SSH preflight |
| BE | `5e5bb29`, `5fc4224` | GHCR digest đúng repo, preflight env Compose |
| FE | `5edf6be`, `64e59cb`, `feat/clinical-workflow-ui` | Clinical UI và xóa cache lúc logout |
| FE | `471eb99`, PR #1 | Merge clinical UI vào main |
| FE | `66a7620`, `ci/frontend-ec2` | Next.js/ESLint 16.4.6 cho production |
| FE | `7b2e058`, `bc4cfbe` | Image standalone, GHCR/EC2 rollback, tách publish diagnostics |
| FE | `e71b404a3efb`, PR #2 | Merge pipeline FE vào main |

Các thay đổi đã được tách commit/nhánh theo nội dung; việc merge main do các thao tác trong phiên tạo ra commit merge riêng. Không coi nhánh local đang mở là phiên bản EC2 nếu chưa đối chiếu image/revision.

### 14.2. Kết quả kiểm tra đã ghi nhận

- Backend suite tại mốc CI/security: **93 tests, 0 failure, 0 error, 1 skipped**. Test skipped không phải coverage thành công.
- Backend: actionlint, Bash/ShellCheck, rollback/publish regression, migration protection, runtime PostgreSQL/Redis/Flyway smoke và CodeQL/image scan trong các run đã xanh.
- FE cuối: **5 unittest methods** có subcases rollout/pull/config/health/reload/revision/digest; actionlint, Bash và ShellCheck đạt.
- FE: TypeScript đạt; ESLint còn hai warning có sẵn ở ChatWindow effect và điều hướng trong axios interceptor, không có lint error trong lần kiểm tra.
- Linux amd64 image build thành công; bước Next.js build local ở mốc cuối khoảng **23,6 giây**; runtime non-root, health và 14 assets kiểm tra được. Không so thời gian toàn Docker build gồm tải dependency với thời gian compiler riêng.
- FE dependency audit sau nâng Next.js: **0 critical, 9 high** với `--omit=dev`; không nói hệ thống hết vulnerability. Tổng audit có dev dependencies là phép đếm khác.
- [BE run 43909016451](https://github.com/thphatts/NexClinic-Backend/actions/runs/43909016451): CI/publish xanh, SSH upload từng fail 255.
- [BE run 43910930989](https://github.com/thphatts/NexClinic-Backend/actions/runs/43910930989): upload SSH qua, deploy fail do image ref sai.
- [FE main run 44040616038](https://github.com/thphatts/NexClinic-Fontend/actions/runs/44040616038): pipeline main thành công.
- [FE dispatch 44040804734](https://github.com/thphatts/NexClinic-Fontend/actions/runs/44040804734): publish/deploy thành công, phục vụ revision `bc4cfbe`.
- DNS, HTTPS valid, HTTP redirect, homepage/release/health/doctors public đều đã được kiểm tra. Các kết quả không thay thế acceptance test mục 4.

### 14.3. Việc còn lại theo thứ tự ưu tiên

1. Chạy và lưu kết quả Certbot `renew --dry-run`, theo dõi cron log và hạn certificate.
2. Kiểm thử auth/refresh/chat/VNPay/clinical theo role qua HTTPS, ghi rõ đạt/lỗi và response thực tế.
3. Xác nhận DB mới là nguồn dữ liệu production; đưa backup ra ngoài EC2, thử restore rồi mới lên kế hoạch ngừng stack cũ. Không xóa volume chỉ vì số lượng bản ghi bằng nhau.
4. Giảm tài nguyên stack trùng/nâng năng lực EC2 theo số liệu thực tế; 1 GiB vẫn chật cho FE + Java + PostgreSQL + Redis và các stack cũ. Không tăng heap hoặc swap thay cho phân tích.
5. Xử lý `KnowledgeIndexingService` lazy-loading Person.names; kiểm tra index AI thực sự tồn tại.
6. Rà soát role contract, quyền dữ liệu theo bác sĩ/bệnh nhân và quy tắc thanh toán/đóng Visit, không chỉ quyền hiển thị FE.
7. Xử lý các HIGH advisories còn lại. FE workflow hiện không có gate npm audit/Trivy như BE; không tự suy ra scan đã bảo vệ FE toàn diện.
8. BE reload proxy sau container replacement, timeout startup và khả năng rollout BE/FE đồng thời cần được hoàn thiện. Ghi nhận đây là rủi ro, chưa tự sửa trong công việc xuất tài liệu.
9. Quản lý cấu hình TLS/network trong version control hoặc cơ chế triển khai nhất quán; các override trên EC2 hiện quan trọng, không được vô tình bỏ khi recreate proxy.
10. Xác nhận Render auto-deploy/Vercel deployment còn cần dùng không; không có bằng chứng các dịch vụ này đã bị xóa hoặc tắt.

### 14.4. File tham chiếu trong workspace

- [Backend deploy chi tiết](EC2-DEPLOY.md).
- [Backend security scan](SECURITY-SCAN.md).
- [Frontend deploy chi tiết](../../fe/docs/EC2-FRONTEND.md).
- [Frontend UI guide](../../fe/UI-GUIDE.md).
- [Backend production Compose](../deploy/docker-compose.ec2.yml) và [script](../deploy/ec2-deploy.sh).
- [Frontend Dockerfile](../../fe/Dockerfile), [script deploy](../../fe/deploy/ec2-frontend-deploy.sh), [workflow](../../fe/.github/workflows/frontend-ci.yml).

Tài liệu là bản xuất tổng hợp; không thay đổi cấu hình ứng dụng hoặc thực hiện rollback/dọn dữ liệu khi được tạo.
