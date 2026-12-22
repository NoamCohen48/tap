package io.github.noamcohen48.tap.daemon.grpc

import io.github.noamcohen48.tap.api.v1.CaptureEvidenceRequest
import io.github.noamcohen48.tap.api.v1.CaptureEvidenceResponse
import io.github.noamcohen48.tap.api.v1.EvidenceMoment
import io.github.noamcohen48.tap.api.v1.EvidenceServiceGrpcKt
import io.github.noamcohen48.tap.api.v1.GetEvidenceRequest
import io.github.noamcohen48.tap.api.v1.GetEvidenceResponse
import io.github.noamcohen48.tap.daemon.core.TapDaemon

/** The screens captured around commands (`evidence.proto`, `.docs/step-evidence.md`). */
class EvidenceService(
    private val daemon: TapDaemon,
) : EvidenceServiceGrpcKt.EvidenceServiceCoroutineImplBase() {
    override suspend fun captureEvidence(request: CaptureEvidenceRequest): CaptureEvidenceResponse =
        reply {
            val attached = daemon.attachedDevice(request.attachedDeviceId, request.clientConnectionId)
            val image = if (request.hasImage()) request.image else attached.evidenceRules.image
            val id = daemon.evidence.capture(attached, EvidenceMoment.EVIDENCE_MOMENT_ON_REQUEST, image, step = STEP.get())
            CaptureEvidenceResponse.newBuilder().setEvidenceId(id).build()
        }

    override suspend fun getEvidence(request: GetEvidenceRequest): GetEvidenceResponse =
        reply {
            argument(request.evidenceId.isNotBlank()) { "evidence_id is required" }
            daemon.evidence.get(request.evidenceId)
        }
}
