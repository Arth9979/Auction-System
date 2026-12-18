package com.example.auctionsystem.gateway

import io.grpc.Status
import io.grpc.StatusRuntimeException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

// Every StatusRuntimeException a blocking stub throws, in any controller, ends up here.
@RestControllerAdvice
class GrpcErrorHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    @ExceptionHandler(StatusRuntimeException::class)
    fun handle(e: StatusRuntimeException): ProblemDetail {
        val code = e.status.code
        val http = toHttpStatus(code)
        val detail = if (http.is5xxServerError) {
            // Our fault or a backend's: log everything, tell the client nothing internal.
            log.warn("Backend call failed with {}", code, e)
            serverErrorDetail(code)
        } else {
            // The client's fault: the backend's message is written for them ("bid of 650 is too low...").
            e.status.description ?: http.reasonPhrase
        }
        return ProblemDetail.forStatusAndDetail(http, detail).apply {
            setProperty("grpcStatus", code.name)
        }
    }

    private fun toHttpStatus(code: Status.Code): HttpStatus = when (code) {
        Status.Code.INVALID_ARGUMENT, Status.Code.OUT_OF_RANGE -> HttpStatus.BAD_REQUEST
        Status.Code.NOT_FOUND -> HttpStatus.NOT_FOUND
        // The request was fine, but the current state says no (closed, too low, no money, lost a race).
        Status.Code.ALREADY_EXISTS, Status.Code.ABORTED, Status.Code.FAILED_PRECONDITION -> HttpStatus.CONFLICT
        Status.Code.UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED
        Status.Code.PERMISSION_DENIED -> HttpStatus.FORBIDDEN
        Status.Code.RESOURCE_EXHAUSTED -> HttpStatus.TOO_MANY_REQUESTS
        Status.Code.UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE
        Status.Code.DEADLINE_EXCEEDED -> HttpStatus.GATEWAY_TIMEOUT
        else -> HttpStatus.INTERNAL_SERVER_ERROR
    }

    private fun serverErrorDetail(code: Status.Code): String = when (code) {
        Status.Code.UNAVAILABLE -> "A backend service is unavailable. Try again shortly."
        Status.Code.DEADLINE_EXCEEDED -> "A backend service did not answer in time. The request may or may not have taken effect."
        else -> "Internal error."
    }
}