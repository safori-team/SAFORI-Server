variable "env" {
  description = "환경 이름 (alpha | prod). 리소스 이름, EC2 Name 태그(safori-<env>), DB 스키마(safori_<env>)에 쓰인다"
  type        = string

  validation {
    condition     = contains(["alpha", "prod"], var.env)
    error_message = "env 는 alpha 또는 prod."
  }
}

variable "region" {
  type    = string
  default = "ap-northeast-2"
}

# ── EC2 ─────────────────────────────────────────────────────────────────────
variable "instance_count" {
  description = "public subnet(AZ)에 번갈아 배치. 모두 같은 Tunnel 에 replica 로 붙는다"
  type        = number
}

variable "auto_recovery" {
  description = "true 면 ASG(최소·최대 = instance_count)로 띄우고 앱 헬스 실패 시 자동 교체. 정지/시작으로 쓰는 환경은 false"
  type        = bool
  default     = false
}

variable "auto_recovery_suspended" {
  description = <<-EOT
    true 면 ASG 의 헬스체크·교체를 멈춘다(출시 전). 인스턴스를 정지/시작해도 ASG 가 교체하지 않는다.
    출시할 때 false 로 바꿔 apply. 멈춘 동안 Unhealthy 로 보고된 인스턴스는 재개 직후 교체될 수 있다.
  EOT
  type        = bool
  default     = false
}

variable "instance_type" {
  description = "앱 3g + otel 192m + cloudflared 128m 를 띄우므로 메모리 4GB 이상"
  type        = string
  default     = "t3a.medium"
}

variable "root_volume_gb" {
  type    = number
  default = 30
}

variable "app_dir" {
  description = "deploy.yml 의 APP_DIR"
  type        = string
  default     = "/opt/safori"
}

variable "docker_network" {
  description = "deploy.yml 의 DOCKER_NETWORK"
  type        = string
  default     = "safori-net"
}


variable "env_repo_url" {
  description = "Safori-Back-Env 레포 SSH URL"
  type        = string
  default     = "git@github.com:safori-team/Safori-Back-Env.git"
}

# ── 감정 분석 파이프라인 ─────────────────────────────────────────────────────
variable "emotion_pipeline_enabled" {
  description = "요청 큐 → 오케스트레이터 트리거 활성화. 실제 코드 배포 전에는 false"
  type        = bool
  default     = false
}

variable "emotion_analysis_image_uri" {
  description = "분석 Lambda 이미지 URI. 이미지 push 전에는 빈 값 → 함수 생성 안 함"
  type        = string
  default     = ""
}

variable "emotion_orchestrator_max_concurrency" {
  description = <<-EOT
    요청 큐 → 오케스트레이터 동시 실행 상한. 오케스트레이터가 분석 함수를 동기로 기다리므로
    실제 Lambda 동시 실행은 이 값의 2배가 되고, 같은 계정의 alpha·prod 가 계정 한도를 나눠 쓴다.
    한도 2 일 때 일기 30건이 몰리면 마지막 건이 큐에서 약 230초 기다렸다(2026-12 부하 테스트).
  EOT
  type        = number
  default     = 2

  validation {
    condition     = var.emotion_orchestrator_max_concurrency >= 2 && var.emotion_orchestrator_max_concurrency <= 1000
    error_message = "SQS 이벤트 소스의 maximum_concurrency 는 2~1000 이다."
  }
}

# ── 공용 리소스 이름 (shared 스택) ───────────────────────────────────────────
variable "github_repo" {
  type    = string
  default = "safori-team/SAFORI-Server"
}

variable "ecr_repository_name" {
  type    = string
  default = "safori-server"
}
