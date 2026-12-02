{{/* Image reference of a workload: <registry>/<name>:<tag> */}}
{{- define "votee.image" -}}
{{- printf "%s/%s:%s" .root.Values.image.registry .name .root.Values.image.tag -}}
{{- end -}}

{{/*
Every deployable the chart runs, keyed by its Kubernetes name. Workers are all the voting-worker image with their own arguments.
Returns a dict: name -> {image, command, args, kind, ...}
*/}}
{{- define "votee.allWorkloads" -}}
{{- $all := dict -}}
{{- range $name, $w := .Values.workloads -}}
{{- $_ := set $all $name (merge (dict "kind" "service") $w) -}}
{{- end -}}
{{- $workerSecrets := .Values.workerSecrets | default list -}}
{{- range $name, $w := .Values.workers -}}
{{- $_ := set $all $name (dict "kind" "worker" "image" "voting-worker" "command" (list "voting-worker") "args" $w.args "go" true "replicas" 1 "identity" "voting-worker" "secrets" (concat (list (dict "env" "VOTEE_SIGNALS_KEY" "secret" "signals-key")) $workerSecrets) "database" (dict "context" "voting" "secret" "db-voting-worker" "env" "VOTEE_WORKER_DATABASE_URL") "resources" (dict "requests" (dict "cpu" "100m" "memory" "64Mi") "limits" (dict "memory" "256Mi"))) -}}
{{- end -}}
{{- toYaml $all -}}
{{- end -}}

{{/*
Identities that read Secrets Manager. Each has its own service account, secret store, Kubernetes Secret and IAM role; the
name matches the Terraform workload. All workers share the voting-worker identity, like they share one image and database
role. Jobs add voting-migrate and db-bootstrap.
*/}}
{{- define "votee.identities" -}}
{{- $ids := dict -}}
{{- range $name, $w := (include "votee.allWorkloads" . | fromYaml) -}}
{{- if eq $w.kind "worker" -}}
{{- $_ := set $ids "voting-worker" $w -}}
{{- else -}}
{{- $_ := set $ids $name $w -}}
{{- end -}}
{{- end -}}
{{- $_ := set $ids "voting-migrate" (merge (dict "kind" "job") (index .Values "voting-migrate")) -}}
{{- toYaml $ids -}}
{{- end -}}

{{- define "votee.labels" -}}
app.kubernetes.io/name: {{ .name }}
app.kubernetes.io/part-of: votee
{{- with .component }}
app.kubernetes.io/component: {{ . }}
{{- end }}
app.kubernetes.io/managed-by: {{ .root.Release.Service }}
{{- end -}}

{{/* Name of the Kubernetes Secret ESO creates for a workload */}}
{{- define "votee.secretName" -}}
{{- printf "%s-secrets" . -}}
{{- end -}}

{{/*
Environment of a workload as a list: static values, endpoints, and secret references.
Input: dict "root" $ "name" <name> "w" <workload>
*/}}
{{- define "votee.env" -}}
{{- $root := .root -}}
{{- $w := .w -}}
{{- $secret := include "votee.secretName" ($w.identity | default .name) -}}
{{- range $root.Values.commonSecrets }}
- name: {{ .env }}
  valueFrom: { secretKeyRef: { name: {{ $secret }}, key: {{ .env }} } }
{{- end }}
{{- range ($w.secrets | default list) }}
- name: {{ .env }}
  valueFrom: { secretKeyRef: { name: {{ $secret }}, key: {{ .env }} } }
{{- end }}
{{- if $w.database }}
{{- $db := index $root.Values.endpoints.databases $w.database.context }}
- name: DB_USER
  valueFrom: { secretKeyRef: { name: {{ $secret }}, key: DB_USER } }
- name: DB_PASSWORD
  valueFrom: { secretKeyRef: { name: {{ $secret }}, key: DB_PASSWORD } }
{{- if $w.database.spring }}
- name: SPRING_DATASOURCE_URL
  value: jdbc:postgresql://{{ $db.host }}:{{ $db.port }}/votee?currentSchema={{ $w.database.context }}
- name: SPRING_DATASOURCE_USERNAME
  value: $(DB_USER)
- name: SPRING_DATASOURCE_PASSWORD
  value: $(DB_PASSWORD)
{{- else }}
- name: {{ $w.database.env }}
  value: postgres://$(DB_USER):$(DB_PASSWORD)@{{ $db.host }}:{{ $db.port }}/votee?sslmode={{ $root.Values.endpoints.databaseSslMode | default "require" }}
{{- end }}
{{- end }}
{{- if $w.go }}
- { name: VOTEE_KAFKA_BROKERS, value: {{ $root.Values.endpoints.kafkaBrokers | quote }} }
- { name: VOTEE_REDIS_ADDR, value: {{ $root.Values.endpoints.redisAddr | quote }} }
{{- range $k, $v := $root.Values.goEnv }}
- { name: {{ $k }}, value: {{ $v | quote }} }
{{- end }}
{{- end }}
{{- if $w.spring }}
- { name: SPRING_KAFKA_BOOTSTRAP_SERVERS, value: {{ $root.Values.endpoints.kafkaBrokers | quote }} }
{{- range $k, $v := $root.Values.springEnv }}
- { name: {{ $k }}, value: {{ $v | quote }} }
{{- end }}
{{- end }}
{{- range $k, $v := ($w.env | default dict) }}
- { name: {{ $k }}, value: {{ $v | quote }} }
{{- end }}
{{- end -}}
