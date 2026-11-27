# Migration Notes

## 1. Migration Summary

- **Source Repository:** [https://github.com/Navya-1803/fundo-notes-backend](https://github.com/Navya-1803/fundo-notes-backend) (`develop` branch — note that the source `main` branch contained only `README.md`, while all application source code, Maven configuration, and tests were located on `develop`).
- **Target Repository:** [https://github.com/Deepanwitha06/FundooNotesBackend](https://github.com/Deepanwitha06/FundooNotesBackend) (verified empty prior to migration).
- **Target Owner / Maintainer:** CH. Deepanwitha (`Deepanwitha06`).
- **Original Author Attribution:** Navya Raj (`Navya-1803`). All original `@author Navya Raj` Javadoc tags and core business logic in inherited Java files have been preserved.

---

## 2. Files Migrated (Inherited Implementation)

All project files from the source repository's `develop` branch were migrated without removing any implemented features or altering existing API contracts:

- **Build & Wrapper:** `pom.xml`, `mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, `.gitattributes`, `.gitignore`
- **Application Entry Point:** `src/main/java/com/fundoo/notes/FundooNotesApplication.java`
- **Entities (`entity/`):** `User.java`, `Note.java`
- **Repositories (`repository/`):** `UserRepository.java`, `NoteRepository.java`
- **DTOs (`dto/request/`, `dto/response/`):** `UserRegisterRequestDto.java`, `LoginRequestDto.java`, `NoteRequestDto.java`, `ReminderRequestDto.java`, `NoteExcelRow.java`, `UserResponseDto.java`, `LoginResponseDto.java`, `NoteResponseDto.java`, `ApiErrorResponseDto.java`
- **Services (`service/`, `service/impl/`):** `UserService.java`, `UserServiceImpl.java`, `NoteService.java`, `NoteServiceImpl.java`, `TokenService.java`, `JwtTokenService.java`, `PasswordService.java`, `PasswordServiceImpl.java`, `RedisService.java`, `RedisServiceImpl.java`, `OtpService.java`, `OtpServiceImpl.java`, `UserRegistrationEventPublisher.java`, `JmsUserRegistrationEventPublisher.java`, `UserRegistrationEventConsumer.java`, `ReminderEventPublisher.java`, `RabbitMQReminderProducer.java`, `RabbitMQReminderConsumer.java`
- **Controllers (`controller/`):** `UserController.java`, `NoteController.java`, `ReminderController.java`, `RedisController.java`, `BatchJobController.java`, `ExcelImportController.java`
- **Configuration (`config/`):** `PasswordConfig.java`, `ObjectMapperConfig.java`, `JmsConfig.java`, `RabbitMQConfig.java`, `RedisConfig.java`, `CacheConfig.java`, `BatchConfig.java`, `ExcelNoteImportConfig.java`
- **Events & Exceptions (`event/`, `exception/`):** `UserRegistrationEvent.java`, `ReminderEvent.java`, `DuplicateEmailException.java`, `InvalidCredentialsException.java`, `NoteNotFoundException.java`, `GlobalExceptionHandler.java`
- **AOP Aspects (`aspect/`):** `LoggingAspect.java`, `PerformanceAspect.java`
- **Resources & Original Tests:** `src/main/resources/application.properties`, `src/test/resources/application.properties`, and all 49 original test/support classes (165 tests).

---

## 3. Features Included

1. **User Management:** Registration (`POST /api/users/register`), Login (`POST /api/users/login`), email normalization, duplicate email check (`409`), BCrypt password hashing, and asynchronous ActiveMQ `UserRegistrationEvent` publishing.
2. **Notes Management:** JWT-authenticated note creation (`POST /api/notes`), Redis-cached dashboard listing sorted pinned-first then newest (`GET /api/notes`), pin/unpin toggle (`PATCH /api/notes/{noteId}/pin`), archive/unarchive toggle (`PATCH /api/notes/{noteId}/archive`), and trash/restore toggle (`PATCH /api/notes/{noteId}/trash`) with strict per-user ownership isolation.
3. **Reminders:** JWT-authenticated reminder scheduling (`POST /api/reminders`) via RabbitMQ direct exchange (`notes.exchange` -> `reminder.queue`).
4. **Redis & OTPs:** Key-value save/get/delete (`/api/redis/*`) and 6-digit single-use OTP generation/verification (`/api/redis/otp/*`).
5. **Spring Batch & Excel Import:** Trash cleanup job (`POST /api/batch/run`) and `.xlsx` bulk note import (`POST /api/batch/import/notes`) via Apache POI.
6. **Exception Handling & AOP:** Unified `ApiErrorResponseDto` responses via `GlobalExceptionHandler`, entry/exit/exception logging (`LoggingAspect`), and slow-method timing alerts (`PerformanceAspect`).

---

## 4. Modifications Performed (CH. Deepanwitha)

Clearly distinguished from the inherited implementation above:

### Security & Configuration Improvements
- **`src/main/resources/application.properties`:**
  - Removed hardcoded fallback credentials (`DB_PASSWORD:root`, `JWT_SECRET:...`, `spring.activemq.user=admin`, `spring.activemq.password=admin`, `spring.rabbitmq.username=guest`, `spring.rabbitmq.password=guest`).
  - Externalized configuration to environment variables: `SERVER_PORT`, `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `JPA_SHOW_SQL`, `JWT_SECRET`, `JWT_EXPIRATION_MS`, `ACTIVEMQ_BROKER_URL`, `ACTIVEMQ_USER`, `ACTIVEMQ_PASSWORD`, `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`, `MESSAGING_LISTENERS_ENABLED`, `REDIS_HOST`, and `REDIS_PORT`.
  - Changed `spring.jpa.show-sql` default to `false` (configurable via `JPA_SHOW_SQL`).
- **`.env.example` (Created):** Added a documented template showing all required and optional environment variables for local execution without committing real secrets.
- **`.gitignore` (Updated):** Added `.env`, `.env.local`, and `.env.*.local` so local secret files are excluded from Git.

### Testing Additions
- **`src/test/java/com/fundoo/notes/FundooNotesIntegrationTest.java` (Created):** Added 2 end-to-end integration tests (`@SpringBootTest` + `MockMvc` + H2) verifying the complete HTTP request lifecycle across real controllers, services, JWT generation/validation, BCrypt hashing, JPA persistence, user isolation, Excel `.xlsx` upload import, and batch trash cleanup without mocking core service or repository layers.

### Documentation Changes
- **`README.md` (Completely Rewritten):** Authored comprehensive documentation covering project overview, problem statement, objectives, verified feature inventory, exact technology stack, Mermaid architecture/sequence/ER diagrams, complete folder structure, full 15-endpoint REST API specification, database schema, setup/execution instructions, testing guide, realistic future enhancements, and author/original attribution.
- **`MIGRATION_NOTES.md` (Created):** Documented migration provenance, modifications, security updates, build/test results, and remaining environment dependencies.

---

## 5. Code Quality Review Notes & Observations

- Architecture cleanly follows `Controller -> Service (Interface/Impl) -> Repository -> Entity` with constructor-based dependency injection throughout.
- Passwords are hashed using `BCryptPasswordEncoder` and omitted from `User.toString()`, `UserResponseDto`, and `LoggingAspect`.
- `NoteController` and `ReminderController` validate JWTs via `TokenService.extractUserId(token)` and scope all note queries by `userId`.
- **Observed Architectural Limitation (Preserved for Compatibility):** `/api/redis/**` and `/api/batch/**` endpoints do not require an `Authorization` header, and `spring-boot-starter-security` filter chains are not enabled (only `spring-security-crypto` is used). Securing those administrative/utility endpoints is documented under Future Enhancements.
- **Deprecation Warnings Observed at Compile Time:** `BatchConfig.java` (line 50) and `ExcelNoteImportConfig.java` (line 66) trigger a compiler warning for `StepBuilder.chunk(int, PlatformTransactionManager)` in Spring Batch 6 (Spring Boot 4.1.2). Preserved as-is since it compiles and passes all batch tests cleanly.

---

## 6. Build, Test, and Startup Verification

- **Java Used:** JDK 21 (`21.0.10`, `JAVA_HOME` configured for Maven Wrapper).
- **Test Execution Command:** `.\mvnw.cmd test` (after `cmd /c "rmdir /s /q target"` to clear a OneDrive directory lock during `clean`; baseline `.\mvnw.cmd clean test` prior to edits passed all 165 original tests).
- **Final Test Results:** **167 tests run, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESS`, including all 165 inherited unit/slice/JPA/batch tests + 2 new `FundooNotesIntegrationTest` end-to-end tests).
- **Application Startup Verification (`.\mvnw.cmd spring-boot:run`):**
  - Application initialized Spring Boot 4.1.2, resolved all externalized environment variables, and started Spring Data JPA / Tomcat setup.
  - Startup halted at `entityManagerFactory` initialization with `CJCommunicationsException: Communications link failure` (`Connection refused`) because MySQL (`localhost:3306`) is not running in this environment. Redis (`6379`), RabbitMQ (`5672`), and ActiveMQ (`61616`) are also not running locally.

---

## 7. Remaining Requirements for Live Execution & GitHub Push

1. **Local Services:** Start MySQL (`3306`), Redis (`6379`), RabbitMQ (`5672`), and optionally ActiveMQ (`61616`), then supply the environment variables listed in `.env.example` before running `.\mvnw.cmd spring-boot:run`.
2. **GitHub Authentication:** Local Git repository has been initialized (`main` branch) with remote `origin` pointing to `https://github.com/Deepanwitha06/FundooNotesBackend.git`. Because Windows Credential Manager currently holds credentials for a different GitHub account (`gopikrishna1536`) and global Git user config is set to `gopi`, no commit or push was executed automatically. Authenticate as `Deepanwitha06`, set local `user.name`/`user.email`, commit, and push to `origin main`.
