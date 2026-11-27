# Fundoo Notes Backend

[![Java](https://img.shields.io/badge/Java-21-orange.svg)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.2-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Build](https://img.shields.io/badge/Build-Maven-blue.svg)](https://maven.apache.org/)

A RESTful backend service for **Fundoo Notes** built with **Java 21** and **Spring Boot 4.1.2**. It provides JWT-authenticated user registration and login, personal note management (create, dashboard listing, pin/unpin, archive/unarchive, trash/restore), asynchronous event messaging via **ActiveMQ (JMS)** and **RabbitMQ (AMQP)**, **Redis** caching and OTP generation/verification, **Spring Batch** background jobs (trash cleanup and Excel `.xlsx` bulk note import), and **Spring AOP** cross-cutting logging and performance monitoring.

---

## Table of Contents

- [A. Project Overview](#a-project-overview)
- [B. Problem Statement](#b-problem-statement)
- [C. Objectives](#c-objectives)
- [D. Features](#d-features)
- [E. Technology Stack](#e-technology-stack)
- [F. System Architecture](#f-system-architecture)
- [G. Complete Folder Structure](#g-complete-folder-structure)
- [H. Implementation Details](#h-implementation-details)
- [I. API Documentation](#i-api-documentation)
- [J. Authentication Workflow](#j-authentication-workflow)
- [K. Database Design](#k-database-design)
- [L. Application Workflow](#l-application-workflow)
- [M. Installation and Setup](#m-installation-and-setup)
- [N. Running the Application](#n-running-the-application)
- [O. Testing](#o-testing)
- [P. Future Enhancements](#p-future-enhancements)
- [Q. Author & Attribution](#q-author--attribution)

---

## A. Project Overview

**Fundoo Notes Backend** is a modular, layered Spring Boot REST API inspired by modern cloud note-taking applications (such as Google Keep). It enables users to securely register accounts, authenticate using JSON Web Tokens (JWT), organize notes across active, pinned, archived, and trashed states, schedule asynchronous reminders, manage one-time passwords (OTPs) via Redis, and run batch maintenance and Excel import pipelines.

### Real-World Relevance
Modern productivity applications require more than basic CRUD operations. They need:
- Secure credential storage (`BCrypt`) and stateless token verification (`JWT`).
- Strict per-user data isolation so users can only view or mutate their own notes.
- Low-latency read performance via distributed caching (`Redis`).
- Asynchronous decoupling for notifications and reminders (`JMS / ActiveMQ` and `AMQP / RabbitMQ`).
- Operational maintenance and bulk data ingestion (`Spring Batch` + `Apache POI`).
- Centralized exception formatting and non-invasive observability (`@RestControllerAdvice` + `Spring AOP`).

---

## B. Problem Statement

Managing personal notes at scale introduces several engineering challenges:
1. **Access Control & Privacy**: Notes belong to individual users and must remain strictly isolated from unauthorized access.
2. **State Lifecycle Management**: Notes transition across multiple states—active, pinned, archived, and trashed—requiring consistent state rules (for example, archived or trashed notes must not remain pinned, and trashed notes cannot be pinned or archived until restored).
3. **Performance & Responsiveness**: Repeatedly querying the relational database for dashboard notes increases latency, while slow tasks (welcome notifications, reminder processing, bulk imports, and trash cleanup) can block HTTP request threads if executed synchronously.
4. **Data Consistency & Error Reporting**: Validation failures, missing resources, and authentication errors must return consistent, predictable API error payloads without leaking internal stack traces or sensitive fields such as passwords.

This backend solves these problems through a clean Spring Boot layered architecture combining relational persistence (MySQL/JPA), Redis caching, asynchronous message brokers, Spring Batch chunk processing, and AOP observability.

---

## C. Objectives

- Provide a secure user registration and login workflow using BCrypt password hashing and HMAC-SHA JWT tokens.
- Implement user-scoped note creation, dashboard retrieval (pinned first, newest first), pinning, archiving, and trashing/restoring.
- Cache per-user dashboard note lists in Redis and automatically evict stale cache entries on note mutations.
- Decouple user registration welcome events (ActiveMQ JMS) and note reminder events (RabbitMQ AMQP) from synchronous HTTP requests.
- Expose Redis key-value operations and 6-digit single-use OTP generation/verification APIs.
- Automate permanent deletion of expired trashed notes and bulk `.xlsx` note imports using Spring Batch.
- Standardize validation, error responses, logging, and method execution timing across the application.

---

## D. Features

Only features actually implemented in the codebase are documented below:

### 1. User Management
- **User Registration (`POST /api/users/register`)**: Validates input fields, normalizes emails (trimmed & lowercased), prevents duplicate email registration (`409 Conflict`), hashes passwords with `BCryptPasswordEncoder`, persists the `User` entity, and publishes a `UserRegistrationEvent` to ActiveMQ (best-effort; registration succeeds even if ActiveMQ is unavailable).
- **User Login (`POST /api/users/login`)**: Validates email and password against the stored BCrypt hash, returning a signed JWT on success or `401 Unauthorized` on invalid credentials.
- *Note*: Endpoints for logout/token blacklisting, user profile retrieval/editing, forgot password, and reset password are **not** currently exposed in `UserController`.

### 2. Notes Management
All `/api/notes` endpoints require a valid JWT in the `Authorization` header (`Bearer <token>` or raw token) and enforce ownership via `NoteRepository.findByIdAndUserId(noteId, userId)`:
- **Create Note (`POST /api/notes`)**: Trims title, validates length (`<= 100` title, `<= 2000` description), links the note to the authenticated user, and evicts the user's dashboard cache.
- **Dashboard Retrieval (`GET /api/notes`)**: Returns active notes (`archived = false` and `trashed = false`), sorted with **pinned notes first**, then **most recently created**. Results are cached per user ID in Redis (`notes` cache, prefix `fundoo:notes::`, 10-minute TTL).
- **Pin / Unpin Toggle (`PATCH /api/notes/{noteId}/pin`)**: Toggles `pinned`. Rejects trashed notes with `400 Bad Request`. Evicts cache.
- **Archive / Unarchive Toggle (`PATCH /api/notes/{noteId}/archive`)**: Toggles `archived` and automatically sets `pinned = false` when archiving. Rejects trashed notes with `400 Bad Request`. Evicts cache.
- **Trash / Restore Toggle (`PATCH /api/notes/{noteId}/trash`)**: Toggles `trashed` and automatically sets `pinned = false` when moving to trash. Evicts cache.
- *Note*: `NoteRepository` also defines query methods `findByUserId`, `findByUserIdAndArchivedTrueAndTrashedFalse`, `findByUserIdAndTrashedTrue`, and `findByUserIdAndTitleContainingIgnoreCase` for repository-level access, though separate REST endpoints for editing note content, searching, or listing archived/trashed notes are not currently exposed in `NoteController`.

### 3. Asynchronous Note Reminders (RabbitMQ)
- **Schedule Reminder (`POST /api/reminders`)**: Authenticated with JWT; verifies note ownership (`404 Not Found` if owned by another user), validates that `reminderTime` is in the future, publishes a `ReminderEvent` to the RabbitMQ direct exchange (`notes.exchange`, routing key `reminder.created`, durable queue `reminder.queue`), and returns `202 Accepted`. `RabbitMQReminderConsumer` consumes and logs notifications asynchronously.

### 4. Redis Key-Value Store & OTP Service
- **Key-Value Operations**: Save (`POST /api/redis/save`) with default (`3600s`) or custom TTL, retrieve (`GET /api/redis/get/{key}`), and delete (`DELETE /api/redis/delete/{key}`) via `RedisTemplate<String, Object>` using String keys and JSON values.
- **OTP Generation & Verification**: Generates a cryptographically random 6-digit OTP (`SecureRandom`) stored under `otp:<normalized_email>` with a `300s` TTL (`POST /api/redis/otp/generate`), and verifies/deletes single-use OTPs (`POST /api/redis/otp/verify`).

### 5. Spring Batch Processing & Excel Import
- **Trash Cleanup Job (`POST /api/batch/run`)**: Runs `trashCleanupJob` in chunks of 20, reading trashed notes whose `updatedAt` precedes `now - retentionDays` (default `30` days, configurable via `retentionDays` query param) and permanently deleting them from the database.
- **Excel Bulk Note Import (`POST /api/batch/import/notes`)**: Accepts a `.xlsx` multipart upload (`<= 5MB`), parses rows using Apache POI (`WorkbookFactory` / `DataFormatter`), skips rows with missing/oversized titles or unknown owner emails, prevents archived notes from being marked pinned, and persists valid notes in chunks of 50 via `excelNoteImportJob`.

### 6. Cross-Cutting Concerns (Exception Handling & AOP)
- **Global Exception Handling (`GlobalExceptionHandler`)**: Translates custom exceptions, Bean Validation errors, missing headers/params, malformed JSON, and oversized uploads into a uniform `ApiErrorResponseDto`.
- **AOP Logging & Performance Monitoring**: `LoggingAspect` logs method entry, exit, and exceptions across `controller` and `service.impl` packages without logging sensitive arguments. `PerformanceAspect` times execution and logs warnings when methods exceed `app.aop.slow-method-threshold-ms` (default `500 ms`).

---

## E. Technology Stack

| Category | Technology / Library | Version / Detail | Purpose in Project |
|---|---|---|---|
| **Language** | Java | JDK 21 | Core programming language |
| **Framework** | Spring Boot | 4.1.2 | Application bootstrap, auto-configuration, DI |
| **Web** | Spring Web MVC (`spring-boot-starter-webmvc`) | Included in Boot 4.1.2 | REST controllers and HTTP request handling |
| **Validation** | Jakarta Validation (`spring-boot-starter-validation`) | Included in Boot 4.1.2 | DTO and parameter constraint validation |
| **Persistence** | Spring Data JPA / Hibernate | Included in Boot 4.1.2 | ORM entities, repositories, transactions |
| **Database (Prod)** | MySQL (`mysql-connector-j`) | Runtime driver | Relational persistence (`fundoo_notes`) |
| **Security & Auth** | `spring-security-crypto` (`BCryptPasswordEncoder`) | Included in Boot 4.1.2 | Password hashing and verification |
| **JWT** | JJWT (`jjwt-api`, `jjwt-impl`, `jjwt-jackson`) | 0.13.0 | HMAC-SHA JWT creation, parsing, and verification |
| **Messaging (JMS)** | Spring ActiveMQ (`spring-boot-starter-activemq`) | Included in Boot 4.1.2 | Asynchronous `UserRegistrationEvent` queue |
| **Messaging (AMQP)** | Spring AMQP / RabbitMQ (`spring-boot-starter-amqp`) | Included in Boot 4.1.2 | Asynchronous `ReminderEvent` direct exchange/queue |
| **Cache & KV Store** | Spring Data Redis & Spring Cache | Included in Boot 4.1.2 | Notes dashboard caching, generic KV store, OTP TTL store |
| **Batch Processing** | Spring Batch (`spring-boot-starter-batch`) | Included in Boot 4.1.2 | Chunked trash cleanup and Excel import jobs |
| **Excel Parsing** | Apache POI (`poi-ooxml`) | 5.4.1 | Reading `.xlsx` workbooks for bulk note import |
| **AOP** | Spring AOP / AspectJ (`spring-boot-starter-aspectj`) | Included in Boot 4.1.2 | Centralized logging and execution-time monitoring |
| **Monitoring** | Spring Boot Actuator (`spring-boot-starter-actuator`) | Included in Boot 4.1.2 | Operational endpoints (`/actuator/*`) |
| **Serialization** | Jackson (`jackson-databind`) | Included in Boot 4.1.2 | JSON serialization for APIs, Redis, JMS, RabbitMQ |
| **Logging** | SLF4J / Logback | Included in Boot 4.1.2 | Console structured logging |
| **Testing** | JUnit 5, Mockito, MockMvc, H2 (`com.h2database:h2`) | Test scope | Unit, WebMvc, DataJpa, Batch, and Integration tests |
| **Build Tool** | Apache Maven + Maven Wrapper (`mvnw` / `mvnw.cmd`) | Wrapper included | Dependency management, compilation, and testing |

---

## F. System Architecture

The application follows a classic **layered architecture** augmented by event-driven messaging, distributed caching, batch jobs, and AOP cross-cutting aspects:

```mermaid
flowchart TD
    Client["REST Client (Postman / curl / Frontend)"] --> Dispatcher["Spring Web MVC DispatcherServlet"]
    Dispatcher --> Controllers["Controllers (User, Note, Reminder, Redis, Batch, ExcelImport)"]
    Controllers --> Validation["Jakarta Bean Validation (@Valid / @Validated)"]
    Controllers -.-> AOP["AOP Aspects (LoggingAspect & PerformanceAspect)"]
    Controllers -.-> ExHandler["GlobalExceptionHandler (@RestControllerAdvice)"]
    Controllers --> Services["Service Layer Interfaces & Implementations"]
    Services -.-> AOP
    Services --> TokenSvc["JwtTokenService & PasswordServiceImpl"]
    Services --> Repos["Spring Data JPA Repositories (UserRepository, NoteRepository)"]
    Repos --> MySQL[("MySQL Database (fundoo_notes)")]
    Services --> Redis[("Redis (Dashboard Cache, KV Store, OTPs)")]
    Services --> ActiveMQ["ActiveMQ Queue (user.registration.queue)"]
    Services --> RabbitMQ["RabbitMQ Exchange -> Queue (reminder.queue)"]
    ActiveMQ --> JmsConsumer["UserRegistrationEventConsumer"]
    RabbitMQ --> RabbitConsumer["RabbitMQReminderConsumer"]
    Controllers --> Batch["Spring Batch (trashCleanupJob, excelNoteImportJob)"]
    Batch --> Repos
```

### Architectural Layers
1. **Controller Layer (`controller`)**: Exposes REST endpoints, validates incoming DTOs/parameters, extracts `Authorization` headers, and delegates to services.
2. **Service Layer (`service`, `service.impl`)**: Encapsulates business rules, password encoding, JWT parsing/generation, ownership enforcement, caching annotations, and event publishing.
3. **Repository Layer (`repository`)**: Spring Data JPA interfaces providing derived queries scoped by `userId` or `email`.
4. **Entity Layer (`entity`)**: JPA-managed `User` and `Note` models with `@PrePersist` and `@PreUpdate` timestamp lifecycle hooks.
5. **DTO Layer (`dto.request`, `dto.response`)**: Separates external API contracts from persistence entities and prevents exposing sensitive fields (such as `User.password`).
6. **Configuration Layer (`config`)**: Bean definitions for `BCryptPasswordEncoder`, `ObjectMapper`, ActiveMQ listener factory, RabbitMQ exchange/queue/binding, RedisTemplate, RedisCacheConfiguration, and Spring Batch jobs.
7. **Exception Layer (`exception`)**: Custom runtime exceptions and `@RestControllerAdvice` translating failures into `ApiErrorResponseDto`.
8. **Aspect Layer (`aspect`)**: `@Aspect` components for method entry/exit/exception logging and slow-execution warnings.

---

## G. Complete Folder Structure

```text
FundooNotesBackend/
├── .env.example                                     # Sample environment variables for local setup
├── .gitattributes
├── .gitignore
├── .mvn/
│   └── wrapper/
│       └── maven-wrapper.properties
├── mvnw                                             # Unix/macOS Maven wrapper script
├── mvnw.cmd                                         # Windows Maven wrapper script
├── pom.xml                                          # Maven dependencies and build plugins
├── MIGRATION_NOTES.md                               # Migration, security, and verification log
├── README.md                                        # Project documentation
└── src/
    ├── main/
    │   ├── java/com/fundoo/notes/
    │   │   ├── FundooNotesApplication.java          # Spring Boot entry point
    │   │   ├── aspect/
    │   │   │   ├── LoggingAspect.java               # Entry/exit/exception logging aspect
    │   │   │   └── PerformanceAspect.java           # Execution timing & slow-method alert aspect
    │   │   ├── config/
    │   │   │   ├── BatchConfig.java                 # trashCleanupJob batch configuration
    │   │   │   ├── CacheConfig.java                 # Redis cache TTL & prefix ("fundoo:") config
    │   │   │   ├── ExcelNoteImportConfig.java       # excelNoteImportJob & Apache POI reader
    │   │   │   ├── JmsConfig.java                   # ActiveMQ @JmsListener container factory
    │   │   │   ├── ObjectMapperConfig.java          # Jackson ObjectMapper for event JSON
    │   │   │   ├── PasswordConfig.java              # BCryptPasswordEncoder bean
    │   │   │   ├── RabbitMQConfig.java              # DirectExchange, durable Queue, Binding, JSON converter
    │   │   │   └── RedisConfig.java                 # RedisTemplate<String, Object> serializers
    │   │   ├── controller/
    │   │   │   ├── BatchJobController.java          # POST /api/batch/run
    │   │   │   ├── ExcelImportController.java       # POST /api/batch/import/notes
    │   │   │   ├── NoteController.java              # /api/notes endpoints
    │   │   │   ├── RedisController.java             # /api/redis & /api/redis/otp endpoints
    │   │   │   ├── ReminderController.java          # POST /api/reminders
    │   │   │   └── UserController.java              # /api/users/register & /api/users/login
    │   │   ├── dto/
    │   │   │   ├── request/
    │   │   │   │   ├── LoginRequestDto.java
    │   │   │   │   ├── NoteExcelRow.java
    │   │   │   │   ├── NoteRequestDto.java
    │   │   │   │   ├── ReminderRequestDto.java
    │   │   │   │   └── UserRegisterRequestDto.java
    │   │   │   └── response/
    │   │   │       ├── ApiErrorResponseDto.java
    │   │   │       ├── LoginResponseDto.java
    │   │   │       ├── NoteResponseDto.java
    │   │   │       └── UserResponseDto.java
    │   │   ├── entity/
    │   │   │   ├── Note.java                        # JPA entity mapped to "notes"
    │   │   │   └── User.java                        # JPA entity mapped to "users"
    │   │   ├── event/
    │   │   │   ├── ReminderEvent.java
    │   │   │   └── UserRegistrationEvent.java
    │   │   ├── exception/
    │   │   │   ├── DuplicateEmailException.java
    │   │   │   ├── GlobalExceptionHandler.java
    │   │   │   ├── InvalidCredentialsException.java
    │   │   │   └── NoteNotFoundException.java
    │   │   ├── repository/
    │   │   │   ├── NoteRepository.java
    │   │   │   └── UserRepository.java
    │   │   └── service/
    │   │       ├── NoteService.java
    │   │       ├── OtpService.java
    │   │       ├── PasswordService.java
    │   │       ├── RedisService.java
    │   │       ├── ReminderEventPublisher.java
    │   │       ├── TokenService.java
    │   │       ├── UserRegistrationEventPublisher.java
    │   │       ├── UserService.java
    │   │       └── impl/
    │   │           ├── JmsUserRegistrationEventPublisher.java
    │   │           ├── JwtTokenService.java
    │   │           ├── NoteServiceImpl.java
    │   │           ├── OtpServiceImpl.java
    │   │           ├── PasswordServiceImpl.java
    │   │           ├── RabbitMQReminderConsumer.java
    │   │           ├── RabbitMQReminderProducer.java
    │   │           ├── RedisServiceImpl.java
    │   │           ├── UserRegistrationEventConsumer.java
    │   │           └── UserServiceImpl.java
    │   └── resources/
    │       └── application.properties               # Externalized environment-based configuration
    └── test/
        ├── java/com/fundoo/notes/
        │   ├── FundooNotesApplicationTests.java     # Spring context load test
        │   ├── FundooNotesIntegrationTest.java      # Full end-to-end API & batch integration tests
        │   ├── aspect/                              # LoggingAspectTest, PerformanceAspectTest
        │   ├── config/                              # Batch, Cache, Excel, JMS, ObjectMapper, Password, RabbitMQ, Redis tests
        │   ├── controller/                          # MockMvc slice tests for all 6 controllers
        │   ├── dto/                                 # Request & response DTO validation/serialization tests
        │   ├── entity/                              # UserTest, NoteTest
        │   ├── event/                               # UserRegistrationEventTest, ReminderEventTest
        │   ├── exception/                           # Exception & GlobalExceptionHandler tests
        │   ├── repository/                          # @DataJpaTest repository tests
        │   ├── service/impl/                        # Service, cache, JWT, OTP, JMS, RabbitMQ, Redis tests
        │   └── support/                             # ExcelTestFiles & ExcelTestFilesTest
        └── resources/
            └── application.properties               # H2 in-memory & test-only configuration
```

---

## H. Implementation Details

### Key Components & Interactions
- **`UserController` & `UserServiceImpl`**:
  - `register()` normalizes email (`trim().toLowerCase()`), checks `UserRepository.existsByEmail()`, hashes the raw password via `PasswordService`, saves `User`, and emits `UserRegistrationEvent` via `UserRegistrationEventPublisher`.
  - `login()` fetches the user by normalized email, verifies the password via `PasswordService.matches()`, and issues a JWT via `TokenService.generateToken(user)`.
- **`JwtTokenService`**:
  - Enforces a minimum 32-byte UTF-8 HMAC-SHA signing secret (`app.jwt.secret`) at startup.
  - Embeds `userId` as JWT `sub` (subject) and `email` as an extra claim (`email`), signed with `Keys.hmacShaKeyFor(...)`.
  - `extractUserId(token)` accepts either `Bearer <token>` or a raw token and throws `InvalidCredentialsException` (`401`) if blank, malformed, tampered, or expired.
- **`NoteController` & `NoteServiceImpl`**:
  - Every operation extracts `userId` from the JWT and confirms the user still exists in `UserRepository`.
  - `getAllNotes()` uses `@Cacheable(value = "notes", key = "@jwtTokenService.extractUserId(#token)")` and returns a mutable `ArrayList<NoteResponseDto>` sorted by `pinned` descending, then `createdAt` descending.
  - All mutating methods (`createNote`, `pinNote`, `archiveNote`, `trashNote`) use `@CacheEvict(value = "notes", key = "@jwtTokenService.extractUserId(#token)")`.
- **`ReminderController`, `RabbitMQReminderProducer`, & `RabbitMQReminderConsumer`**:
  - `ReminderController` validates ownership via `noteService.getNoteById(noteId, token)` before publishing `ReminderEvent` to `notes.exchange`. If RabbitMQ is down, `RabbitMQReminderProducer` throws `IllegalStateException` (`500`).
- **`RedisServiceImpl` & `OtpServiceImpl`**:
  - `RedisServiceImpl` wraps `RedisTemplate<String, Object>` with positive TTL validation and key non-blank validation.
  - `OtpServiceImpl` stores 6-digit OTPs under `otp:<email>` with `app.redis.otp-expiration` TTL (`300s`) and deletes the key upon successful `verifyOtp`.
- **`BatchConfig` & `ExcelNoteImportConfig`**:
  - `trashCleanupJob`: `ListItemReader<Note>` (`@StepScope`) -> `ItemProcessor<Note, Note>` (skips restored notes) -> `ItemWriter<Note>` (`deleteAll`, chunk size `20`).
  - `excelNoteImportJob`: Reads first sheet of `.xlsx` file (row 1 header; columns: `Title | Description | Owner Email | Pinned | Archived`) -> validates title (`<= 100` chars, non-blank) and owner email existence -> persists valid `Note` entities in chunks of `50`.

---

## I. API Documentation

### Standard Error Response Format
All errors handled by `GlobalExceptionHandler` return `ApiErrorResponseDto`:

```json
{
  "timestamp": "2026-11-27T14:30:00.123",
  "status": 404,
  "error": "Not Found",
  "message": "Note not found with id: 99",
  "path": "/api/notes/99/pin"
}
```

For `@Valid` DTO validation errors (`400 Bad Request`), `validationErrors` is also included:

```json
{
  "timestamp": "2026-11-27T14:30:00.123",
  "status": 400,
  "error": "Bad Request",
  "message": "Validation failed",
  "path": "/api/users/register",
  "validationErrors": {
    "email": "Enter a valid email",
    "password": "Password must be at least 8 characters and contain a letter and a digit"
  }
}
```

### Endpoint Summary

| Group | Method | Endpoint | Auth Required (`Authorization`) | Success Status |
|---|---|---|---|---|
| Users | `POST` | `/api/users/register` | No | `201 Created` |
| Users | `POST` | `/api/users/login` | No | `200 OK` |
| Notes | `POST` | `/api/notes` | Yes (`Bearer <token>`) | `201 Created` |
| Notes | `GET` | `/api/notes` | Yes (`Bearer <token>`) | `200 OK` |
| Notes | `PATCH` | `/api/notes/{noteId}/pin` | Yes (`Bearer <token>`) | `200 OK` |
| Notes | `PATCH` | `/api/notes/{noteId}/archive` | Yes (`Bearer <token>`) | `200 OK` |
| Notes | `PATCH` | `/api/notes/{noteId}/trash` | Yes (`Bearer <token>`) | `200 OK` |
| Reminders | `POST` | `/api/reminders` | Yes (`Bearer <token>`) | `202 Accepted` |
| Redis | `POST` | `/api/redis/save` | No | `201 Created` |
| Redis | `GET` | `/api/redis/get/{key}` | No | `200 OK` |
| Redis | `DELETE` | `/api/redis/delete/{key}` | No | `200 OK` |
| Redis OTP | `POST` | `/api/redis/otp/generate` | No | `200 OK` |
| Redis OTP | `POST` | `/api/redis/otp/verify` | No | `200 OK` |
| Batch | `POST` | `/api/batch/run` | No | `200 OK` |
| Batch Excel | `POST` | `/api/batch/import/notes` | No | `200 OK` |

---

### 1. User Endpoints (`/api/users`)

#### `POST /api/users/register`
Registers a new user account.
- **Auth**: Public
- **Headers**: `Content-Type: application/json`
- **Request Body**:
  ```json
  {
    "firstName": "Deepanwitha",
    "lastName": "CH",
    "email": "deepanwitha@example.com",
    "password": "Password123"
  }
  ```
  - Constraints: `firstName` (2–50 chars, non-blank), `lastName` (optional, max 50 chars), `email` (valid email, non-blank), `password` (min 8 chars, at least 1 letter & 1 digit).
- **Responses**:
  - `201 Created`:
    ```json
    {
      "id": 1,
      "firstName": "Deepanwitha",
      "lastName": "CH",
      "email": "deepanwitha@example.com",
      "createdAt": "2026-11-27T14:35:10.123"
    }
    ```
  - `400 Bad Request`: Validation failure.
  - `409 Conflict`: Email already registered.

#### `POST /api/users/login`
Authenticates an existing user and issues a JWT.
- **Auth**: Public
- **Headers**: `Content-Type: application/json`
- **Request Body**:
  ```json
  {
    "email": "deepanwitha@example.com",
    "password": "Password123"
  }
  ```
- **Responses**:
  - `200 OK`:
    ```json
    {
      "token": "eyJhbGciOiJIUzM4NCJ9...",
      "message": "Login successful"
    }
    ```
  - `400 Bad Request`: Missing/invalid email or blank password.
  - `401 Unauthorized`: Unknown email or wrong password.

---

### 2. Note Endpoints (`/api/notes`)

#### `POST /api/notes`
Creates a new note for the authenticated user and evicts their cached dashboard.
- **Auth**: Required (`Authorization: Bearer <token>`)
- **Headers**: `Authorization: Bearer <token>`, `Content-Type: application/json`
- **Request Body**:
  ```json
  {
    "title": "Project Checklist",
    "description": "Finalize README and verify Spring Boot tests"
  }
  ```
  - Constraints: `title` (non-blank, max 100 chars), `description` (optional, max 2000 chars).
- **Responses**:
  - `201 Created`:
    ```json
    {
      "id": 10,
      "title": "Project Checklist",
      "description": "Finalize README and verify Spring Boot tests",
      "pinned": false,
      "archived": false,
      "trashed": false,
      "createdAt": "2026-11-27T14:40:00.000",
      "updatedAt": "2026-11-27T14:40:00.000"
    }
    ```
  - `400 Bad Request`: Blank or oversized title/description.
  - `401 Unauthorized`: Missing, invalid, or expired token.

#### `GET /api/notes`
Retrieves active (non-archived, non-trashed) notes for the authenticated user, sorted pinned-first then newest-first (cached in Redis).
- **Auth**: Required (`Authorization: Bearer <token>`)
- **Responses**:
  - `200 OK`: JSON array of `NoteResponseDto` objects.
  - `401 Unauthorized`: Missing, invalid, or expired token.

#### `PATCH /api/notes/{noteId}/pin`
Toggles the `pinned` flag on a note owned by the user.
- **Auth**: Required (`Authorization: Bearer <token>`)
- **Path Parameter**: `noteId` (`Long`)
- **Responses**:
  - `200 OK`: Updated `NoteResponseDto`.
  - `400 Bad Request`: Note is currently in trash (`"A note in trash cannot be pinned"`).
  - `401 Unauthorized`: Invalid/missing token.
  - `404 Not Found`: Note does not exist or belongs to another user.

#### `PATCH /api/notes/{noteId}/archive`
Toggles the `archived` flag. Archiving automatically clears `pinned`.
- **Auth**: Required (`Authorization: Bearer <token>`)
- **Path Parameter**: `noteId` (`Long`)
- **Responses**:
  - `200 OK`: Updated `NoteResponseDto`.
  - `400 Bad Request`: Note is currently in trash (`"A note in trash cannot be archived"`).
  - `401 Unauthorized`: Invalid/missing token.
  - `404 Not Found`: Note does not exist or belongs to another user.

#### `PATCH /api/notes/{noteId}/trash`
Toggles the `trashed` flag (moves to trash or restores from trash). Trashing automatically clears `pinned`.
- **Auth**: Required (`Authorization: Bearer <token>`)
- **Path Parameter**: `noteId` (`Long`)
- **Responses**:
  - `200 OK`: Updated `NoteResponseDto`.
  - `401 Unauthorized`: Invalid/missing token.
  - `404 Not Found`: Note does not exist or belongs to another user.

---

### 3. Reminder Endpoint (`/api/reminders`)

#### `POST /api/reminders`
Schedules a reminder for an existing note owned by the caller via RabbitMQ.
- **Auth**: Required (`Authorization: Bearer <token>`)
- **Request Body**:
  ```json
  {
    "noteId": 10,
    "reminderTime": "2026-12-01T09:00:00",
    "message": "Review sprint demo slides"
  }
  ```
  - Constraints: `noteId` (`@NotNull`), `reminderTime` (`@NotNull`, `@Future`), `message` (optional, max 255 chars).
- **Responses**:
  - `202 Accepted`:
    ```json
    {
      "message": "Reminder scheduled successfully",
      "noteId": 10,
      "reminderTime": "2026-12-01T09:00:00"
    }
    ```
  - `400 Bad Request`: Past `reminderTime` or validation error.
  - `401 Unauthorized`: Invalid/missing token.
  - `404 Not Found`: Note not found or owned by another user.
  - `500 Internal Server Error`: RabbitMQ broker unavailable.

---

### 4. Redis & OTP Endpoints (`/api/redis`)

#### `POST /api/redis/save`
Saves a key-value pair in Redis.
- **Query Parameters**: `key` (required, non-blank), `value` (required, non-blank), `ttlSeconds` (optional, positive `Long`; defaults to `3600`).
- **Response (`201 Created`)**:
  ```json
  {
    "message": "Value saved",
    "key": "greeting"
  }
  ```

#### `GET /api/redis/get/{key}`
Reads a value from Redis by key.
- **Path Parameter**: `key`
- **Responses**:
  - `200 OK`: `{"key": "greeting", "value": "hello"}`
  - `404 Not Found`: `{"message": "Key not found or expired", "key": "greeting"}`

#### `DELETE /api/redis/delete/{key}`
Deletes a key from Redis.
- **Path Parameter**: `key`
- **Response (`200 OK`)**: `{"key": "greeting", "deleted": true}`

#### `POST /api/redis/otp/generate`
Generates a 6-digit OTP stored in Redis for 300 seconds. (Returned in response body for testing since no SMTP mail sender is attached.)
- **Query Parameter**: `email` (required, valid email)
- **Response (`200 OK`)**:
  ```json
  {
    "message": "OTP generated",
    "otp": "482910"
  }
  ```

#### `POST /api/redis/otp/verify`
Verifies a 6-digit OTP and deletes it on success.
- **Query Parameters**: `email` (required, valid email), `otp` (required, 6 digits `\\d{6}`)
- **Responses**:
  - `200 OK`: `{"verified": true, "message": "OTP verified"}`
  - `400 Bad Request`: `{"verified": false, "message": "Invalid or expired OTP"}`

---

### 5. Batch & Excel Import Endpoints (`/api/batch`)

#### `POST /api/batch/run`
Triggers `trashCleanupJob` to permanently delete trashed notes older than `retentionDays`.
- **Query Parameter**: `retentionDays` (optional, `>= 0`; defaults to `app.batch.trash-retention-days` = `30`).
- **Response (`200 OK`)**:
  ```json
  {
    "jobName": "trashCleanupJob",
    "jobExecutionId": 1,
    "status": "COMPLETED",
    "notesRead": 3,
    "notesDeleted": 3
  }
  ```

#### `POST /api/batch/import/notes`
Imports notes from an `.xlsx` spreadsheet via `excelNoteImportJob`.
- **Content-Type**: `multipart/form-data`
- **Form Part**: `file` (`.xlsx` file, max `5MB`)
- **Excel Format (First Sheet, Row 1 Header)**:

  | Title | Description | Owner Email | Pinned | Archived |
  |---|---|---|---|---|
  | Groceries | Milk and bread | deepanwitha@example.com | yes | no |

  - Boolean flags accept `true`, `yes`, `y`, `1` (case-insensitive). Rows with missing/oversized titles or unknown owner emails are skipped and logged.
- **Responses**:
  - `200 OK` (`COMPLETED`) or `400 Bad Request` (`FAILED` / invalid extension / empty file):
    ```json
    {
      "jobName": "excelNoteImportJob",
      "fileName": "notes.xlsx",
      "status": "COMPLETED",
      "rowsRead": 3,
      "notesImported": 2,
      "rowsSkipped": 1
    }
    ```

---

## J. Authentication Workflow

1. **Registration**: Client posts registration data to `/api/users/register`. `UserServiceImpl` hashes the password using `BCryptPasswordEncoder` (never storing plaintext passwords) and saves the `User`.
2. **Login**: Client posts email and password to `/api/users/login`. `UserServiceImpl` verifies the password with `PasswordService.matches(...)`.
3. **Token Generation**: `JwtTokenService` builds a JJWT token with `sub = userId`, `claim("email", user.getEmail())`, `iat`, and `exp` (`86400000 ms` / 24h default), signed using the HMAC-SHA key derived from `JWT_SECRET`.
4. **Protected API Access**: Client sends `Authorization: Bearer <token>` on `/api/notes/**` and `/api/reminders`.
5. **Token Validation & Ownership Check**: `JwtTokenService.extractUserId(token)` strips `"Bearer "`, validates signature and expiration, and resolves the `User` from `UserRepository`. Every note lookup uses `findByIdAndUserId(noteId, userId)`.
6. **Logout / Token Invalidation**: *Not currently implemented* (stateless JWT expires after `app.jwt.expiration-ms`).

```mermaid
sequenceDiagram
    participant C as Client
    participant UC as UserController
    participant US as UserServiceImpl
    participant PS as PasswordServiceImpl
    participant TS as JwtTokenService
    participant NC as NoteController
    participant NS as NoteServiceImpl
    participant DB as MySQL

    C->>UC: POST /api/users/register
    UC->>US: register(dto)
    US->>PS: encode(rawPassword)
    US->>DB: save(User with BCrypt hash)
    UC-->>C: 201 Created (UserResponseDto)

    C->>UC: POST /api/users/login
    UC->>US: login(dto)
    US->>DB: findByEmail(email)
    US->>PS: matches(rawPassword, hash)
    US->>TS: generateToken(user)
    UC-->>C: 200 OK (JWT)

    C->>NC: GET /api/notes (Authorization: Bearer JWT)
    NC->>NS: getAllNotes(token)
    NS->>TS: extractUserId(token)
    TS-->>NS: userId
    NS->>DB: findByUserIdAndArchivedFalseAndTrashedFalse(userId)
    NC-->>C: 200 OK (List of NoteResponseDto)
```

---

## K. Database Design

- **Database**: MySQL (`fundoo_notes`), automatically created via JDBC URL parameter `createDatabaseIfNotExist=true`.
- **Schema Management**: Hibernate `spring.jpa.hibernate.ddl-auto=update` and Spring Batch `spring.batch.jdbc.initialize-schema=always` (creates `BATCH_*` metadata tables).

```mermaid
erDiagram
    USERS {
        bigint id PK
        varchar first_name
        varchar last_name
        varchar email UK
        varchar password
        datetime created_at
        datetime updated_at
    }
    NOTES {
        bigint id PK
        varchar title
        varchar description
        boolean pinned
        boolean archived
        boolean trashed
        bigint user_id FK
        datetime created_at
        datetime updated_at
    }
    USERS ||--o{ NOTES : "owns"
```

### Entities & Constraints
- **`users` (`User`)**: `id` (auto-increment PK), `first_name` (not null, max 50), `last_name` (max 50), `email` (not null, unique, max 100), `password` (not null BCrypt hash), `created_at` (non-updatable), `updated_at`.
- **`notes` (`Note`)**: `id` (auto-increment PK), `title` (not null, max 100), `description` (max 2000), `pinned`, `archived`, `trashed`, `user_id` (not null `@ManyToOne(fetch = FetchType.LAZY)` FK to `users.id`), `created_at` (non-updatable), `updated_at`.

---

## L. Application Workflow

1. **Client Request**: HTTP request arrives at Spring Boot's embedded Tomcat server and is routed by `DispatcherServlet` to the matching `@RestController`.
2. **Input Binding & Validation**: `@RequestBody` / `@RequestParam` values are deserialized and validated via `@Valid` or `@Validated`. Validation errors are intercepted immediately by `GlobalExceptionHandler`.
3. **AOP Interception**: `LoggingAspect` logs method entry (`DEBUG`) and `PerformanceAspect` starts a high-resolution `System.nanoTime()` timer.
4. **Business Execution & Auth**: For protected endpoints, `NoteServiceImpl` / `ReminderController` invokes `JwtTokenService.extractUserId(token)` and verifies the user exists.
5. **Data, Cache & Messaging**:
   - JPA repositories persist or query `MySQL`.
   - `@Cacheable` / `@CacheEvict` synchronize dashboard lists in `Redis`.
   - `JmsTemplate` and `RabbitTemplate` emit asynchronous JSON events to `ActiveMQ` and `RabbitMQ`.
6. **Response & Cleanup**: `PerformanceAspect` logs duration (warning if `> 500ms`), `LoggingAspect` logs method exit or exception, and either the JSON response DTO or `ApiErrorResponseDto` is returned to the client.

---

## M. Installation and Setup

### Prerequisites
1. **Java Development Kit (JDK) 21**
2. **Maven** (optional; the included `mvnw` / `mvnw.cmd` Maven Wrapper works out of the box)
3. **MySQL 8.x** running on port `3306`
4. **Redis** running on port `6379`
5. **RabbitMQ** running on port `5672` (required for `/api/reminders` and listener startup when `MESSAGING_LISTENERS_ENABLED=true`)
6. **Apache ActiveMQ** running on port `61616` (optional for registration; failures are caught and logged)

### Clone & Configure
```bash
git clone https://github.com/Deepanwitha06/FundooNotesBackend.git
cd FundooNotesBackend
```

Copy `.env.example` to `.env` (git-ignored) and set your local credentials, or export the environment variables directly in your shell:

| Variable | Required | Default | Description |
|---|---|---|---|
| `SERVER_PORT` | No | `8080` | HTTP server port |
| `DB_URL` | No | `jdbc:mysql://localhost:3306/fundoo_notes?createDatabaseIfNotExist=true` | MySQL JDBC URL |
| `DB_USERNAME` | **Yes** | — | MySQL username |
| `DB_PASSWORD` | **Yes** | — | MySQL password |
| `JPA_SHOW_SQL` | No | `false` | Set `true` to log Hibernate SQL |
| `JWT_SECRET` | **Yes** | — | HMAC-SHA secret (**>= 32 chars**) |
| `JWT_EXPIRATION_MS` | No | `86400000` | Token lifetime in ms (24h) |
| `ACTIVEMQ_BROKER_URL` | No | `tcp://localhost:61616` | ActiveMQ broker URL |
| `ACTIVEMQ_USER` | **Yes** | — | ActiveMQ username |
| `ACTIVEMQ_PASSWORD` | **Yes** | — | ActiveMQ password |
| `RABBITMQ_HOST` | No | `localhost` | RabbitMQ host |
| `RABBITMQ_PORT` | No | `5672` | RabbitMQ AMQP port |
| `RABBITMQ_USERNAME` | **Yes** | — | RabbitMQ username |
| `RABBITMQ_PASSWORD` | **Yes** | — | RabbitMQ password |
| `MESSAGING_LISTENERS_ENABLED` | No | `true` | Enable/disable JMS & RabbitMQ consumers |
| `REDIS_HOST` | No | `localhost` | Redis host |
| `REDIS_PORT` | No | `6379` | Redis port |

---

## N. Running the Application

### Windows (PowerShell)
```powershell
$env:DB_USERNAME="root"
$env:DB_PASSWORD="your_mysql_password"
$env:JWT_SECRET="YourStrongSecretKeyThatIsAtLeast32CharsLong"
$env:ACTIVEMQ_USER="admin"
$env:ACTIVEMQ_PASSWORD="your_activemq_password"
$env:RABBITMQ_USERNAME="guest"
$env:RABBITMQ_PASSWORD="your_rabbitmq_password"

.\mvnw.cmd spring-boot:run
```

### Linux / macOS (Bash)
```bash
export DB_USERNAME=root
export DB_PASSWORD=your_mysql_password
export JWT_SECRET=YourStrongSecretKeyThatIsAtLeast32CharsLong
export ACTIVEMQ_USER=admin
export ACTIVEMQ_PASSWORD=your_activemq_password
export RABBITMQ_USERNAME=guest
export RABBITMQ_PASSWORD=your_rabbitmq_password

./mvnw spring-boot:run
```

Once started, the API is available at `http://localhost:8080`.

---

## O. Testing

The test suite uses **JUnit 5**, **Mockito**, **MockMvc**, **Spring Boot Test**, and an **H2 in-memory database** (`src/test/resources/application.properties`) with messaging listeners disabled and simple in-memory caching—so all tests execute cleanly without external MySQL, Redis, ActiveMQ, or RabbitMQ servers.

### Running Tests
```powershell
# Windows
.\mvnw.cmd clean test
```
```bash
# Linux / macOS
./mvnw clean test
```

### Test Coverage Overview
- **Context & End-to-End Integration**: `FundooNotesApplicationTests`, `FundooNotesIntegrationTest` (full HTTP lifecycle with real JWT, BCrypt, H2 persistence, user isolation, Excel import, and batch trash cleanup).
- **Controllers (`@WebMvcTest`)**: `UserControllerTest`, `NoteControllerTest`, `ReminderControllerTest`, `RedisControllerTest`, `BatchJobControllerTest`, `ExcelImportControllerTest`.
- **Services & Caching**: `UserServiceImplTest`, `NoteServiceImplTest`, `NoteServiceImplCacheTest`, `JwtTokenServiceTest`, `PasswordServiceImplTest`, `RedisServiceImplTest`, `OtpServiceImplTest`, `JmsUserRegistrationEventPublisherTest`, `UserRegistrationEventConsumerTest`, `RabbitMQReminderProducerTest`, `RabbitMQReminderConsumerTest`.
- **Repositories (`@DataJpaTest`)**: `UserRepositoryTest`, `NoteRepositoryTest`.
- **Configuration & Batch**: `BatchConfigTest`, `ExcelNoteImportConfigTest`, `CacheConfigTest`, `JmsConfigTest`, `ObjectMapperConfigTest`, `PasswordConfigTest`, `RabbitMQConfigTest`, `RedisConfigTest`.
- **DTOs, Entities, Events, Exceptions & AOP**: Complete unit test coverage across all DTOs, entities, events, `GlobalExceptionHandler`, `LoggingAspect`, and `PerformanceAspect`.

---

## P. Future Enhancements

- Add a Spring Security `SecurityFilterChain` + JWT authentication filter to also protect `/api/redis/**` and `/api/batch/**` endpoints and support role-based access control.
- Expose REST endpoints for updating note title/description, permanently deleting individual notes, searching notes by title, and listing archived/trashed notes (leveraging the existing `NoteRepository` query methods).
- Add Labels, Note Colors, Collaborators/Sharing, and Pagination/Sorting support.
- Integrate `JavaMailSender` (SMTP) in `UserRegistrationEventConsumer` and `OtpServiceImpl` so welcome emails and OTPs are emailed instead of logged/returned in API responses.
- Implement Forgot Password, Reset Password (using Redis OTP verification), User Profile, and Token Blacklist / Logout endpoints.
- Add OpenAPI / Swagger UI (`springdoc-openapi`) and Docker Compose configuration for one-command local startup of MySQL, Redis, RabbitMQ, and ActiveMQ.

---

## Q. Author & Attribution

- **Maintained & Personalized By:** **CH. Deepanwitha** ([Deepanwitha06](https://github.com/Deepanwitha06))
- **Target Repository:** [https://github.com/Deepanwitha06/FundooNotesBackend](https://github.com/Deepanwitha06/FundooNotesBackend)
- **Original Implementation Attribution:** Core backend implementation migrated from [Navya-1803/fundo-notes-backend](https://github.com/Navya-1803/fundo-notes-backend) (original author: **Navya Raj**, whose `@author Navya Raj` tags are preserved across the inherited source files). See [MIGRATION_NOTES.md](MIGRATION_NOTES.md) for a detailed breakdown of inherited components and modifications.
