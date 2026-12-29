{{/* What a Service, a Deployment and a NetworkPolicy select by. Called with a dict of root ($) and name */}}
{{- define "vortex.selector" -}}
app.kubernetes.io/name: {{ .name }}
app.kubernetes.io/instance: {{ .root.Release.Name }}
{{- end }}

{{- define "vortex.labels" -}}
{{ include "vortex.selector" . }}
app.kubernetes.io/part-of: vortex
app.kubernetes.io/managed-by: {{ .root.Release.Service }}
helm.sh/chart: {{ .root.Chart.Name }}-{{ .root.Chart.Version }}
{{- end }}

{{/* Called with a dict of root ($) and image (one entry of .Values.images) */}}
{{- define "vortex.image" -}}
{{ .image.repository }}:{{ .image.tag | default .root.Chart.AppVersion }}
{{- end }}

{{/* No pod talks to the Kubernetes API, and every one meets the "restricted" pod security standard. Called with the
     UID of the image */}}
{{- define "vortex.podSecurity" -}}
automountServiceAccountToken: false
# The variables Kubernetes would derive from the Services (VORTEX_APP_PORT=tcp://...) look like configuration
enableServiceLinks: false
securityContext:
  runAsNonRoot: true
  runAsUser: {{ . }}
  runAsGroup: {{ . }}
  fsGroup: {{ . }}
  seccompProfile:
    type: RuntimeDefault
{{- end }}

{{- define "vortex.containerSecurity" -}}
securityContext:
  allowPrivilegeEscalation: false
  readOnlyRootFilesystem: true
  capabilities:
    drop: [ALL]
{{- end }}

{{- define "vortex.jwtSecret" -}}
{{- required "secrets.jwt is missing: create a Secret with privateKey.pem and publicKey.pem and pass its name (charts/vortex/README.md)" .Values.secrets.jwt -}}
{{- end }}

{{- define "vortex.databaseSecret" -}}
{{- required "secrets.database is missing: create a Secret with the key password and pass its name (charts/vortex/README.md)" .Values.secrets.database -}}
{{- end }}
