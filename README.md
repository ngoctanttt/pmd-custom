# GitHub PMD

Ứng dụng Java 17+ độc lập dùng JGit và PMD 7.17.0. Không build hoặc thực thi mã từ repository được quét.

## Dùng thử

Mở PowerShell trong thư mục chứa pom.xml và chạy `./run.ps1` nếu đã có JAR. Hoặc chạy `mvn package` với Maven 3.9 và `java -jar target/github-pmd-1.0.0.jar`. Có thể mở pom.xml trong IntelliJ và chạy quality.Server.

Truy cập http://127.0.0.1:8081 từ máy chạy server. Dùng đúng địa chỉ IP vì server kiểm tra Host và Origin. Bấm **Chạy PMD**, sau đó thêm `if (cif == null) return;` vào trước setParameter và chạy lại. Khi chưa đặt GITHUB_REPOS, cổng webhook tắt.

## Kết nối GitHub.com

1. Dừng ứng dụng bằng Ctrl+C. Đặt các biến trong cùng phiên PowerShell 7. Thay owner/repo bằng tên thật, phân cách nhiều repo bằng dấu phẩy.
   
   ```powershell
   $env:GITHUB_REPOS = 'owner/repo,owner/other'
   $env:WEBHOOK_SECRET = Read-Host 'Webhook secret' -MaskInput
   # Chỉ cần cho repo private
   $env:GITHUB_TOKEN = Read-Host 'Fine-grained GitHub token' -MaskInput
   ./run.ps1
   ```

   Tạo chuỗi ngẫu nhiên ít nhất 32 ký tự bằng trình quản lý mật khẩu, lưu và dùng cùng giá trị khi cấu hình webhook. Token chỉ cấp Contents read cho đúng repository. Không dùng token làm webhook secret. Không lưu bí mật trong source hoặc gửi vào chat. Một instance dùng chung secret và token, chỉ gom các repo cùng miền tin cậy.
2. Dùng reverse proxy HTTPS hoặc tunnel tin cậy chuyển tiếp POST /api/v1/webhooks/github tới http://127.0.0.1:8080/api/v1/webhooks/github, giữ nguyên body và header. Giới hạn tốc độ và timeout ở proxy. Không public cổng 8081. Dashboard không đăng nhập, chỉ dành cho máy cá nhân tin cậy.
3. Trong GitHub repository mở Settings → Webhooks → Add webhook. Nhập URL HTTPS có đường dẫn trên, chọn application/json, nhập Secret, bật SSL verification và chọn Just the push event. Giữ Active. Ping đúng chữ ký trả 200.
4. Push thay đổi Java lên branch. Trong Recent Deliveries, HTTP 202 là đã xếp hàng. Xem kết quả theo SHA trên dashboard. HTTP 401 báo chữ ký sai, 403 báo repo chưa đăng ký, 503 báo đầy hàng đợi. Nếu ERROR, kiểm tra token, quyền clone, kết nối mạng, cú pháp và SHA. Có thể redeliver sau khi sửa. Không tự ghi trạng thái lên GitHub hay chặn merge.

## Quy tắc và giới hạn

- Chọn quy tắc chung rồi lưu. Mỗi repo kế thừa các quy tắc chung và có thể bật thêm quy tắc riêng. Cấu hình lưu trong data/rules.json. UI bật/tắt các rule có sẵn. Muốn thêm rule mới, thêm XML vào src/main/resources, đăng ký trong Server.RULES và cập nhật index.html, sau đó build lại.
- NullGuard xét setParameter theo tên hàm, đối số thứ hai là null hoặc biến không primitive. Nhận dạng if kiểm tra == null, điều kiện || và return trực tiếp trong các khối bao quanh. Đây là kiểm tra cú pháp. Có thể cảnh báo nhầm cho hàm trùng tên hoặc bỏ sót biểu thức phức tạp, gán lại, helper và luồng xuyên method.
- ControllerEntity phát hiện tham chiếu kiểu kết thúc bằng Entity trong package có thành phần controller. Chưa kiểm chứng luồng qua Mapper. EmptyCatchBlock là rule chuẩn PMD.
- Push branch quét toàn bộ file Java thay đổi giữa before và after, gồm cả method không sửa trong file đó. Bỏ file xóa, symlink, tag và branch bị xóa. Nếu before toàn số 0 hoặc không có trong cache thì quét toàn bộ cây after. Nếu after không lấy được sẽ báo lỗi. UTF-8, tối đa 2 MB/file, tổng 50 MB Java mỗi lần. Kết quả có thể gồm lỗi cũ. Chưa phân tích dependency liên service.
- JGit fetch các branch vào bare repository trong data/git. Thư mục này chứa mã nguồn và lịch sử, cần giữ riêng tư. Hàng đợi trong bộ nhớ, một worker, tối đa 32 job chờ. Chỉ lưu kết quả mới nhất mỗi repo trong RAM, khởi động lại sẽ mất job và kết quả. Chưa chống phát lại delivery. Bản chạy thử cho repo tin cậy.
- Chạy `mvn test` để kiểm tra. Maven dùng JDK 17 trở lên. Nếu thấy cảnh báo SLF4J thiếu binding, logging nội bộ thư viện bị tắt.

Tài liệu GitHub về [tạo webhook](https://docs.github.com/en/webhooks/using-webhooks/creating-webhooks) và [xác thực chữ ký](https://docs.github.com/en/webhooks/using-webhooks/validating-webhook-deliveries).
