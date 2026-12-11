{{/*
An image of ours. Pinned by digest when the environment gives one (staging and production give one for every image,
deploy/clusters/<env>/release.yaml): <registry>/idleo-<name>@<digest>, so only the bytes that were signed run.
Without one, <registry>/idleo-<name>:<tag> (the Mac's cluster). The tag is required either way: it names the release.
*/}}
{{- define "idleo.image" -}}
{{- $root := index . 0 -}}
{{- $name := index . 1 -}}
{{- $tag := required "images.tag is required: the git commit the images were built from" $root.Values.images.tag -}}
{{- $digest := index ($root.Values.images.digests | default dict) $name | default "" -}}
{{- if $digest -}}
{{- if not (regexMatch "^sha256:[0-9a-f]{64}$" $digest) -}}
{{- fail (printf "images.digests.%s must be sha256:<64 hex digits>, not %s" $name $digest) -}}
{{- end -}}
{{- printf "%s/idleo-%s@%s" $root.Values.images.registry $name $digest -}}
{{- else -}}
{{- printf "%s/idleo-%s:%s" $root.Values.images.registry $name $tag -}}
{{- end -}}
{{- end }}

{{- define "idleo.labels" -}}
app.kubernetes.io/name: {{ index . 1 }}
app.kubernetes.io/instance: {{ (index . 0).Release.Name }}
app.kubernetes.io/part-of: idleo
app.kubernetes.io/managed-by: {{ (index . 0).Release.Service }}
{{- end }}

{{- define "idleo.selector" -}}
app.kubernetes.io/name: {{ index . 1 }}
app.kubernetes.io/instance: {{ (index . 0).Release.Name }}
{{- end }}

{{/*
Every pod's own settings (rule 6, ADR 0045): a fixed non-root user, the runtime's default seccomp profile, no
service-account token (nothing here calls the Kubernetes API) and no service links in its environment.
*/}}
{{- define "idleo.podSecurity" -}}
automountServiceAccountToken: false
enableServiceLinks: false
securityContext:
  runAsNonRoot: true
  runAsUser: {{ . }}
  runAsGroup: {{ . }}
  fsGroup: {{ . }}
  seccompProfile:
    type: RuntimeDefault
{{- end }}

{{/*
Every pod's first init container (ADR 0048, "A new pod's first moments"). k3s's network policy controller, kube-router,
puts a new pod's rules in place only once it has seen the pod: measured 0.3 to 10 s after the pod's first instruction,
and longer on a busy node. Until then the pod reaches anything, the cloud's metadata address and the internet included.
This waits, before any other container starts, until the node's kubelet port stops answering: it answers a pod no rule
covers yet, every pod of ours is denied it, and kube-router writes a pod's rules all at once, so then every one is in
place. Five failures in a row, 100 ms apart, because one alone may only be a busy kubelet. A pod whose rules never arrive
doesn't start. Valkey's image: pinned, allowed, with bash. Kyverno's pod runs the
same container (deploy/infrastructure/base/kyverno.yaml; deploy.sh checks they're the same).
*/}}
{{- define "idleo.networkPolicyWait" -}}
- name: wait-for-network-policy
  image: {{ .Values.valkey.image }}
  imagePullPolicy: IfNotPresent
  command:
    - bash
    - -c
    - |
      deadline=$((SECONDS + 300))
      blocked=0
      until ((blocked == 5)); do
        ((SECONDS < deadline)) || { echo "this pod's network policy isn't in place after 300 s: the node's kubelet port still answers or refuses"; exit 1; }
        timeout 0.3 bash -c "exec 3<>/dev/tcp/$NODE/10250" 2>/dev/null
        if (($? == 124)); then blocked=$((blocked + 1)); else blocked=0; sleep 0.1; fi
      done
  env:
    - name: NODE
      valueFrom:
        fieldRef:
          fieldPath: status.hostIP
  resources:
    requests: { cpu: 5m, memory: 8Mi }
    limits: { memory: 32Mi }
  {{- include "idleo.containerSecurity" . | nindent 2 }}
{{- end }}

{{/* Every container's: a read-only root, every capability dropped, no way to gain privileges. */}}
{{- define "idleo.containerSecurity" -}}
securityContext:
  runAsNonRoot: true
  readOnlyRootFilesystem: true
  allowPrivilegeEscalation: false
  privileged: false
  capabilities:
    drop: [ALL]
  seccompProfile:
    type: RuntimeDefault
{{- end }}

{{/* The control plane's environment, shared by its pods, the migration Job and operator commands. */}}
{{- define "idleo.controlPlaneEnv" -}}
envFrom:
  - configMapRef:
      name: idleo-control-plane
  - secretRef:
      name: {{ .Values.controlPlane.secret }}
env:
  - name: SPRING_DATASOURCE_PASSWORD
    valueFrom:
      secretKeyRef:
        name: {{ .Values.database.applicationSecret }}
        key: password
  - name: VALKEY_PASSWORD
    valueFrom:
      secretKeyRef:
        name: {{ .Values.valkey.secret }}
        key: password
{{- end }}

{{/*
Where one of the addresses is (api, app, host, admin or site): gateway.hosts' if it says, or the domain's own. Called with
(list $ name).
*/}}
{{- define "idleo.host" -}}
{{- $root := index . 0 -}}
{{- $name := index . 1 -}}
{{- $given := index ($root.Values.gateway.hosts | default dict) $name | default "" -}}
{{- if $given -}}
{{- $given -}}
{{- else -}}
{{- $domain := required (printf "domain is required (or gateway.hosts.%s)" $name) $root.Values.domain -}}
{{- ternary $domain (printf "%s.%s" $name $domain) (eq $name "site") -}}
{{- end -}}
{{- end }}

{{/* The addresses this cluster answers for: the API's, and with the web server on, the four sites' (they're Pages' in production). */}}
{{- define "idleo.servedHosts" -}}
{{- if .Values.web.enabled }}
{{- range list "site" "app" "host" "admin" }}
- {{ include "idleo.host" (list $ .) }}
{{- end }}
{{- end }}
- {{ include "idleo.host" (list . "api") }}
{{- end }}

{{/* The ingress's pods (Traefik), as a network policy's peer: the only way in for browsers and API clients. */}}
{{- define "idleo.ingressPeer" -}}
- namespaceSelector:
    matchLabels:
      kubernetes.io/metadata.name: {{ .Values.networkPolicy.ingressNamespace }}
  podSelector:
    matchLabels:
      {{- toYaml .Values.networkPolicy.ingressPodLabels | nindent 6 }}
{{- end }}

{{/* The cluster's DNS (CoreDNS), as a network policy's peer. */}}
{{- define "idleo.dnsPeer" -}}
- namespaceSelector:
    matchLabels:
      kubernetes.io/metadata.name: {{ .Values.networkPolicy.dns.namespace }}
  podSelector:
    matchLabels:
      {{- toYaml .Values.networkPolicy.dns.podLabels | nindent 6 }}
{{- end }}

{{/* The internet, as a network policy's peer: every address but the server's and the cluster's own networks and the
cloud's metadata address (ADR 0048). */}}
{{- define "idleo.internetPeer" -}}
- ipBlock:
    cidr: 0.0.0.0/0
    except:
      {{- toYaml .Values.networkPolicy.internetExcept | nindent 6 }}
{{- end }}

{{/* The Kubernetes API, as network policy rules: its Service's address, and the server's own port behind it, which is
what a policy sees once the Service has been resolved. */}}
{{- define "idleo.apiServerEgress" -}}
- to:
    - ipBlock:
        cidr: {{ .Values.networkPolicy.apiServer.serviceAddress }}/32
  ports:
    - { port: 443, protocol: TCP }
- to:
    - ipBlock:
        cidr: 0.0.0.0/0
  ports:
    - { port: {{ .Values.networkPolicy.apiServer.port }}, protocol: TCP }
{{- end }}

{{/* What the control plane's own pods, and operator commands (the same application), may reach (ADR 0048,
templates/network.yaml): the database, Valkey, DNS, the internet on HTTPS and the mail server; and on the Mac,
development's stand-ins (development.yaml). */}}
{{- define "idleo.controlPlaneClient" -}}
idleo.in/database-client: "true"
idleo.in/valkey-client: "true"
idleo.in/dns-client: "true"
idleo.in/internet-client: "true"
idleo.in/mail-client: "true"
idleo.in/development-client: "true"
{{- end }}

{{/*
The database's address (ADR 0062): the Cluster's -rw Service over TLS, its certificate checked against the Cluster's own
CA and its name (verify-full), so nothing in between can read or answer for it. Called with (list $ cluster).
*/}}
{{- define "idleo.databaseUrl" -}}
{{- $root := index . 0 -}}
jdbc:postgresql://{{ index . 1 }}-rw:5432/{{ $root.Values.database.name }}?sslmode=verify-full&sslrootcert=/etc/idleo/database-ca/ca.crt
{{- end }}

{{/* The live database through its pooler (ADR 0065, database-pooler.yaml): the control plane's. */}}
{{- define "idleo.databasePoolerUrl" -}}
jdbc:postgresql://idleo-database-pooler:5432/{{ .Values.database.name }}?preparedStatementCacheQueries=256&sslmode=verify-full&sslrootcert=/etc/idleo/database-ca/ca.crt
{{- end }}

{{/* The same database's standby, for reports (ADR 0065); the primary while there's no standby. */}}
{{- define "idleo.databaseStandbyUrl" -}}
{{- $root := index . 0 -}}
jdbc:postgresql://{{ index . 1 }}-ro:5432,{{ index . 1 }}-rw:5432/{{ $root.Values.database.name }}?targetServerType=preferSecondary&connectTimeout=3&sslmode=verify-full&sslrootcert=/etc/idleo/database-ca/ca.crt
{{- end }}

{{/* The Cluster's CA certificate alone, never its key, for idleo.databaseUrl. Called with the Cluster's name. */}}
{{- define "idleo.databaseCaVolume" -}}
- name: database-ca
  secret: { secretName: {{ . }}-ca, items: [{ key: ca.crt, path: ca.crt }] }
{{- end }}

{{- define "idleo.databaseCaMount" -}}
- { name: database-ca, mountPath: /etc/idleo/database-ca, readOnly: true }
{{- end }}

{{/* The internal CA's certificate alone, from Valkey's certificate Secret, to check Valkey by (internal-tls.yaml). */}}
{{- define "idleo.valkeyCaVolume" -}}
- name: valkey-ca
  secret: { secretName: idleo-valkey-tls, items: [{ key: ca.crt, path: ca.crt }] }
{{- end }}

{{- define "idleo.valkeyCaMount" -}}
- { name: valkey-ca, mountPath: /etc/idleo/valkey-ca, readOnly: true }
{{- end }}
