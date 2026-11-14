# Employee Excel / FTP synchronization

## Implementation status

Backend source is implemented. No FTP server has been contacted, no migration has
been applied, no employee records have been imported, and no schedule is enabled.
Build and tests have not been run: repository policy requires explicit approval.
The supplied workbook is now readable at docs/NNN to SEC.xlsx. CHINA contains
753 nonempty employee rows; TAIWAN contains 116 (869 total). Both sheets have
English Name, Chinese Name, ID, Mã chìm, Project, Department headers. There are no
duplicate IDs/cards, four blank departments and 108 departments longer than 100
characters. Existing worktree changes are preserved.

## One-time LOCAL import

Run scripts/Import-LocalEmployees.ps1 in the owner's local PowerShell session.
It reads the original workbook directly using Java 21 and the cached PostgreSQL
JDBC driver, and uses the existing .env.android-usb file. It refuses non-LOCAL or
non-loopback database targets. No FTP, backend restart, Docker or Android changes.

This targeted importer maps ID to employee_no, Chinese Name (English fallback)
to name, Mã chìm to card_sn and Department to department. Numeric source IDs/cards
are exact short integers in this workbook and are converted to decimal text.
Project and the unused English name are retained in the original workbook only.
Blank departments preserve existing values or use Unassigned for new employees.
Existing active status is preserved; new employees are active.

It expands employee.department and boarding_event.employee_department_snapshot to
255 characters in the import transaction, consistent with V16. It does not mark
Flyway migrations applied. Future normal Flyway execution can apply V16 safely.
After all conflicts are checked it inserts/updates employees, advances bus versions,
compares every imported row and commits. It prints COMMITTED with verified counts
only after successful commit. A database connection or validation error is failure.

The agent could not execute the import because its runtime denied local socket
connections with Windows error 10013. No actual database import or verification
has taken place. The standalone Java/PowerShell importer has been source-reviewed
but has not been compiled or executed.

## Data contract

`employee.employee_no`, `name`, `department`, `card_sn` receive the explicitly mapped
source columns. Sheet name, one-based header row and exact header labels must be
provided. Header order is irrelevant. Employee numbers and card serials accept exact integer numeric cells below 10^15, or text cells. Large identifiers require text to preserve precision. Source card serials are decimal digits and remain decimal in the database. V18 records DECIMAL format for imported cards; legacy manual card data retains HEX format. Android converts reader HF UID bytes in SEC little-endian order, and EM IDs in their existing big-endian order, to unsigned decimal before comparing. Raw reader hexadecimal values remain in boarding events.

Optional status column requires explicit active/inactive values. Without it,
existing employees retain their status; new employees use the explicit
`newEmployeeActive` mapping option, which defaults to true when omitted or null
(owner confirmed 2026-11-12). Explicit source status still takes precedence.
Missing employees are never deleted or disabled.
An entire workbook is rejected for duplicate identifiers, missing required values,
formula/error cells, unknown status, or another employee's card. Card swaps require
manual reconciliation. Limits: 20 MiB compressed file and 100000 data rows.

The importer locks the employee table, validates every row, then applies one atomic
transaction. Existing IDs and creation dates are preserved. Only changes advance
bus configuration/permission versions. Dispatch rosters and registrations are not
created or modified. Current V13 has removed the old route_employee_permission table.

## Manual import API

Authenticated administrator endpoint:

`POST /api/admin/v1/employees/import?preview=true`

Multipart parts: `file` (Excel) and `mapping` (`application/json`, fields matching
EmployeeExcelReader.Mapping). Preview defaults to true. `preview=false` applies the
same validation and writes the transaction. Result includes total, created, updated,
unchanged and preview. The current application multipart limit is unchanged and may
be lower than the reader's 20 MiB limit. No admin UI has been added.

## FTP synchronization

EmployeeFtpSource supports passive FTP and explicit/implicit FTPS. FTPS uses JVM
certificate trust and hostname validation. SFTP is a different protocol and is not
implemented. Commons Net 3.13.0 API references:
https://commons.apache.org/proper/commons-net/apidocs/org/apache/commons/net/ftp/FTPClient.html
https://commons.apache.org/proper/commons-net/apidocs/org/apache/commons/net/ftp/FTPSClient.html

The server must support MLSD/MLST for UTC file timestamps. Select the newest regular
file matching the configured regex; reject tied newest timestamps, too-new/stale
files, future timestamps, empty files and files that change during download.
The sender should upload with a temporary extension and atomically rename only
after completion. Metadata checks cannot detect every same-size rewrite; atomic
publication is part of the producer contract.

V15 adds employee_sync_state (last accepted timestamp, SHA-256 and filename per
source) and employee_sync_run (start/end, status, counts and non-sensitive error
category). Older snapshots and content changes at the same timestamp are rejected.
Employee changes, cursor advancement and success status commit together. Failures
leave the previous employee data and cursor unchanged. Process termination can
leave RUNNING audit rows; these represent interrupted/unknown outcomes.

EmployeeSyncSchedule.start(settings, mapping, time, zone) registers a daily job.
Nothing invokes start on application startup yet: environment binding awaits owner
approval. No credentials, hosts or daily execution times are hardcoded. A failed run
is recorded and retried at the next daily execution; there is no immediate retry or
startup catch-up. A one-off retry can invoke EmployeeFtpSyncService.sync after
approved operational wiring. There is no public endpoint accepting FTP credentials.
Overlapping replicas serialize database application and cannot roll back a newer
snapshot, though both may download the same file and each records its own run.

## Proposed environment changes (NOT applied)

Files proposed after the owner supplies values: config/environments/local.env.example,
dev.env.example, prod.env.example; services/backend/src/main/resources/application.properties;
docs/environment-configuration.md; selected runtime .env file; a new startup binding
class. Deployment container pass-through must be reviewed before DEV/PROD activation.
All proposed fields are currently absent. No existing configuration value changes.

| Proposed environment field | Proposed value / decision |
| --- | --- |
| EMPLOYEE_SYNC_ENABLED | Keep disabled: owner confirmed supplier FTP integration is not ready |
| EMPLOYEE_SYNC_SOURCE_ID | Owner-supplied stable source identifier |
| EMPLOYEE_SYNC_PROTOCOL | FTP / FTPS_EXPLICIT / FTPS_IMPLICIT, owner confirms |
| EMPLOYEE_SYNC_HOST / PORT | Owner-supplied |
| EMPLOYEE_SYNC_USERNAME / PASSWORD | Owner-supplied; secrets only in runtime settings |
| EMPLOYEE_SYNC_DIRECTORY / FILENAME_REGEX | Owner-supplied directory and exact filename rule |
| EMPLOYEE_SYNC_TIME / ZONE | Owner-supplied daily local time and timezone |
| EMPLOYEE_SYNC_MIN_AGE / MAX_AGE | Owner-approved upload stability / freshness windows |
| EMPLOYEE_SYNC_SHEET / HEADER_ROW | Exact workbook sheet and header row |
| EMPLOYEE_SYNC_EMPLOYEE_NO / NAME / DEPARTMENT / CARD_SN | Verified source header labels |
| EMPLOYEE_SYNC_ACTIVE_COLUMN / ACTIVE_VALUE / INACTIVE_VALUE | Optional verified employment-status mapping |
| EMPLOYEE_SYNC_NEW_EMPLOYEE_ACTIVE | true (owner confirmed); importer already defaults to true |

Do not activate against PROD with copied DEV settings. Specify the initial target
environment before importing actual staff. This is a backend schedule, not a ChatGPT
reminder or cloud automation.

## Verification plan (not executed)

Unit tests: EmployeeExcelReaderTests and EmployeeFtpSourceTests cover reordered
headers, leading zeroes, Vietnamese text, duplicate cards, numeric IDs, formulas,
status parsing, file freshness, latest-file ambiguity and redacted credentials.
They need no environment file, database, Redis, Docker, Android device or FTP server.
From services/backend, proposed LOCAL command:

`./mvnw.cmd -Dtest=EmployeeExcelReaderTests,EmployeeFtpSourceTests test`

EmployeeImportIntegrationTests cover previews, idempotency, changed cards, retained
inactive status, absent employees, bus version invalidation and conflicts before
writes. These require separately approved LOCAL database settings and migration
execution. FTP transport integration, scheduler wiring, concurrent database writes,
download interruption and transaction rollback on database failure still require
integration validation. No tests are claimed to have passed.

2026-11-12 LOCAL correction: V18 applied, 869 existing employees matched against the original workbook and marked DECIMAL. No card values were converted to hexadecimal. Employee 503824 remains 1307535794; raw HF UID B269EF4D resolves to that decimal value. The one-time importer supports --card-format-only after V18 for this verified metadata correction.
