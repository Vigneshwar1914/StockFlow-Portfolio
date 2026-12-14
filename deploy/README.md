# Deployment templates

The [Nginx configuration](nginx/stockflow.conf) serves Angular and forwards API traffic to Spring Boot. The [service template](systemd/stockflow.service) reads separate application and secret files. The managed MySQL example and the optional [local database profile](profiles/ubuntu-a1-local-mysql) describe different targets. Review hostnames, certificate paths, privileges, database identity verification and memory limits before use. Replace example values outside the checkout. These files are illustrative and do not describe a verified deployment of this snapshot.

For systemd environment files, quote values containing spaces and escape backslashes and double quotes inside double-quoted values. Keep secret files readable only by authorized operators and the service. Never source them in a shell.
