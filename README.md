# Notification Service

A backend system for handling asynchronous notifications (email-based), designed with reliability and scalability in mind.

## Local development

The application reads database connection settings from environment variables. Do not commit credentials or local environment files.

| Variable | Required | Default |
|---|---|---|
| `DB_URL` | No | `jdbc:postgresql://localhost:5432/mydb` |
| `DB_USERNAME` | No | `dev` |
| `DB_PASSWORD` | Yes | — |

Example (PowerShell):

```powershell
$env:DB_URL = "jdbc:postgresql://localhost:5432/mydb"
$env:DB_USERNAME = "dev"
$env:DB_PASSWORD = "<your-local-database-password>"
./mvnw spring-boot:run
```

Example (bash):

```bash
export DB_URL="jdbc:postgresql://localhost:5432/mydb"
export DB_USERNAME="dev"
export DB_PASSWORD="<your-local-database-password>"
./mvnw spring-boot:run
```

Use a local-only secret manager or environment variables for credentials. Never paste production credentials into source files, test fixtures, issue comments or logs. If a committed credential was used against a shared or reachable database, rotate it at the database before relying on this configuration change.

## Verification

Run the complete test and verification suite with:

```bash
./mvnw verify
```

The PostgreSQL integration tests use Testcontainers and require Docker.
