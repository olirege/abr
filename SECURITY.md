# Security

## Reporting a vulnerability

Please report security issues through GitHub private vulnerability reporting on this repository:

https://github.com/olirege/abr/security/advisories/new

Do not open a public issue for a vulnerability.

Include the affected version, a short description, and steps to reproduce when you can. You should receive an acknowledgement after the report is reviewed.

## Scope

abr runs the target project's Gradle wrapper and reads that project's build outputs. Treat a report from an untrusted project as untrusted input. Do not point `abr mcp` at a project you would not build yourself.
