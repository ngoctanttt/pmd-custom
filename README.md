# GitHub PMD

Ứng dụng Java 17+ độc lập dùng JGit và PMD 7.17.0. Không build hoặc thực thi mã từ repository được quét.

## Dùng thử

Mở PowerShell trong thư mục chứa pom.xml và chạy `./run.ps1` nếu đã có JAR. Hoặc chạy `mvn package` với Maven 3.9 và `java -jar target/github-pmd-1.0.0.jar`. Có thể mở pom.xml trong IntelliJ và chạy quality.Server.

Truy cập http://127.0.0.1:8081 từ máy chạy server. Dùng đúng địa chỉ IP vì server kiểm tra Host và Origin. Bấm **Chạy PMD**, sau đó thêm `if (cif == null) return;` vào trước setParameter và chạy lại. Khi chưa đặt GITHUB_REPOS, cổng webhook tắt.

## Kết nối GitHub.com

Để thử bằng Cloudflare Quick Tunnel không cần tài khoản, điền cấu hình ở bước 1 và chạy `.\run.ps1`. Mở PowerShell thứ hai trong thư mục dự án, chạy `.\tunnel.ps1` thay cho bước 2. Script dùng cloudflared.exe trong data/tools hoặc PATH. Sao chép cả dòng URL sau `GitHub Payload URL` vào bước 3. Giữ hai cửa sổ mở. Mỗi lần tạo tunnel mới cần cập nhật URL trên GitHub. Chỉ cổng webhook 8080 được chuyển tiếp. Dữ liệu webhook đi qua Cloudflare.

1. Dừng ứng dụng bằng Ctrl+C. Nếu chưa có `.env`, sao chép `.env.example` thành `.env` cạnh pom.xml. Java tự đọc file này từ thư mục làm việc khi khởi động, kể cả khi chạy từ IntelliJ với working directory là thư mục dự án. Biến môi trường hệ thống được ưu tiên. Thay owner/repo bằng tên thật, phân cách nhiều repo bằng dấu phẩy.
   
   ```dotenv
   GITHUB_REPOS=owner/repo,owner/other
   WEBHOOK_SECRET=
   GITHUB_TOKEN=
   ```

   Điền secret. Để PMD đăng report lên PR, tạo token có quyền repository `Pull requests: Read and write` rồi điền vào `GITHUB_TOKEN`. Không commit `.env`.

   Tạo chuỗi ngẫu nhiên ít nhất 32 ký tự bằng trình quản lý mật khẩu, lưu và dùng cùng giá trị khi cấu hình webhook. Token chỉ cấp Contents read cho đúng repository. Không dùng token làm webhook secret. Không lưu bí mật trong source hoặc gửi vào chat. Một instance dùng chung secret và token, chỉ gom các repo cùng miền tin cậy.
2. Dùng reverse proxy HTTPS hoặc tunnel tin cậy chuyển tiếp POST /api/v1/webhooks/github tới http://127.0.0.1:8080/api/v1/webhooks/github, giữ nguyên body và header. Giới hạn tốc độ và timeout ở proxy. Không public cổng 8081. Dashboard không đăng nhập, chỉ dành cho máy cá nhân tin cậy.
3. Trong GitHub repository mở Settings → Webhooks → Add webhook. Nhập URL HTTPS có đường dẫn trên, chọn application/json, nhập Secret, bật SSL verification và chọn Let me select individual events → Pushes và Pull requests. Giữ Active. Ping đúng chữ ký trả 200.
4. Push thay đổi Java lên branch. Trong Recent Deliveries, HTTP 202 là đã xếp hàng. Xem kết quả theo SHA trên dashboard. HTTP 401 báo chữ ký sai, 403 báo repo chưa đăng ký, 503 báo đầy hàng đợi. Nếu ERROR, kiểm tra token, quyền clone, kết nối mạng, cú pháp và SHA. Có thể redeliver sau khi sửa. Không tự ghi trạng thái lên GitHub hay chặn merge.

## Quy tắc và giới hạn

- Chọn quy tắc chung rồi lưu. Mỗi repo kế thừa các quy tắc chung và có thể bật thêm quy tắc riêng. Cấu hình lưu trong data/rules.json. UI bật/tắt các rule có sẵn. Muốn thêm rule mới, thêm XML vào src/main/resources, đăng ký trong Server.RULES và cập nhật index.html, sau đó build lại.
- NullGuard xét setParameter theo tên hàm, đối số thứ hai là null hoặc biến không primitive. Nhận dạng if kiểm tra == null, điều kiện || và return trực tiếp trong các khối bao quanh. Đây là kiểm tra cú pháp. Có thể cảnh báo nhầm cho hàm trùng tên hoặc bỏ sót biểu thức phức tạp, gán lại, helper và luồng xuyên method.
- ControllerEntity phát hiện tham chiếu kiểu kết thúc bằng Entity trong package có thành phần controller. Chưa kiểm chứng luồng qua Mapper. EmptyCatchBlock là rule chuẩn PMD.
- Push branch quét toàn bộ file Java thay đổi giữa before và after, gồm cả method không sửa trong file đó. Bỏ file xóa, symlink, tag và branch bị xóa. Nếu before toàn số 0 hoặc không có trong cache thì quét toàn bộ cây after. Nếu after không lấy được sẽ báo lỗi. UTF-8, tối đa 2 MB/file, tổng 50 MB Java mỗi lần. Kết quả có thể gồm lỗi cũ. Chưa phân tích dependency liên service.
- JGit fetch các branch vào bare repository trong data/git. Thư mục này chứa mã nguồn và lịch sử, cần giữ riêng tư. Hàng đợi trong bộ nhớ, một worker, tối đa 32 job chờ. Khi khởi động lại, các job chưa hoàn tất sẽ mất. Các báo cáo đã ghi trong data/reports vẫn còn trên đĩa. Chưa chống phát lại delivery. Bản chạy thử cho repo tin cậy.
- Chạy `mvn test` để kiểm tra. Maven dùng JDK 17 trở lên. Nếu thấy cảnh báo SLF4J thiếu binding, logging nội bộ thư viện bị tắt.

Tài liệu GitHub về [tạo webhook](https://docs.github.com/en/webhooks/using-webhooks/creating-webhooks) và [xác thực chữ ký](https://docs.github.com/en/webhooks/using-webhooks/validating-webhook-deliveries).

## Đọc báo cáo trước khi merge

Trong dashboard, chọn Pull request và nhập số PR. Mở báo cáo có SHA khớp commit mới nhất trên GitHub. Bấm tên file để đi tới đúng dòng tại SHA đó hoặc tải báo cáo .txt. Dashboard hiển thị 100 lần quét gần nhất, file JSON trong data/reports không tự xóa.

- PR mở mới, mở lại, có commit mới, chuyển sang sẵn sàng review hoặc đổi nhánh đích sẽ tạo báo cáo riêng. JGit lấy refs/pull/<số>/head từ repo đích, tìm commit chung của base và head rồi quét toàn bộ file Java thay đổi còn tồn tại ở head. Nếu không tìm được commit chung, kết quả là ERROR.
- Push vào nhánh có PR có thể tạo hai báo cáo cùng SHA với phạm vi khác nhau. Push riêng vào nhánh đích không tự quét lại tất cả PR. Không có PR thì chỉ có báo cáo push.
- PASS nghĩa là PMD không tìm thấy vi phạm trong phạm vi đã quét. FAIL có ít nhất một vi phạm, có thể gồm lỗi cũ trong file. ERROR là chưa phân tích thành công. Báo cáo chỉ hiển thị trên máy chạy PMD, không gửi comment lên GitHub.
