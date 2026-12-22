package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.CaptureEvidenceRequest
import io.github.noamcohen48.tap.api.v1.CaptureEvidenceResponse
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidenceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.GetEvidenceRequest
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyRequest
import io.github.noamcohen48.tap.api.v1.SetEvidencePolicyResponse
import io.github.noamcohen48.tap.daemon.core.EvidenceRules
import io.github.noamcohen48.tap.daemon.core.TapDaemon

/** The screens captured around commands (`evidence.proto`, `.docs/step-evidence.md`). */
class EvidenceService(
    private val daemon: TapDaemon,
) : EvidenceServiceGrpcKt.EvidenceServiceCoroutineImplBase() {
    override suspend fun captureEvidence(request: CaptureEvidenceRequest): CaptureEvidenceResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val rules = attached.evidenceRules.let { if (request.hasImage()) it.copy(image = request.image) else it }
            val id = daemon.evidence.capture(attached, EvidenceMoment.EVIDENCE_MOMENT_ON_REQUEST, rules, step = STEP.get())
            CaptureEvidenceResponse.newBuilder().setEvidenceId(id).build()
        }

    override suspend fun setEvidencePolicy(request: SetEvidencePolicyRequest): SetEvidencePolicyResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val rules = EvidenceRules.DEFAULT.with(request.policy)
            attached.changeEvidenceRules(rules, STEP.get())
            SetEvidencePolicyResponse.newBuilder().setPolicy(rules.toPolicy()).build()
        }

    override suspend fun getEvidence(request: GetEvidenceRequest): GetEvidenceResponse =
        reply {
            argument(request.evidenceId.isNotBlank()) { "evidence_id is required" }
            daemon.evidence.get(request.evidenceId)
        }
}
