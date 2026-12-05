package com.seohamin.github_proxy.github;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 오류 응답을 GitHub API와 같은 {"message": "..."} 형태로 맞춘다. */
@RestControllerAdvice
public class ApiExceptionHandler {

	@ExceptionHandler(InvalidRequestException.class)
	ResponseEntity<Map<String, String>> handleInvalidRequest(InvalidRequestException ex) {
		return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("message", ex.getMessage()));
	}

	@ExceptionHandler(MethodArgumentTypeMismatchException.class)
	ResponseEntity<Map<String, String>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
		return ResponseEntity.status(HttpStatus.BAD_REQUEST)
				.body(Map.of("message", "Invalid value for parameter '" + ex.getName() + "': " + ex.getValue()));
	}

	@ExceptionHandler(UpstreamUnavailableException.class)
	ResponseEntity<Map<String, String>> handleUpstreamUnavailable(UpstreamUnavailableException ex) {
		return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", ex.getMessage()));
	}

	@ExceptionHandler(GithubApiException.class)
	ResponseEntity<Map<String, String>> handleGithubApi(GithubApiException ex) {
		return ResponseEntity.status(ex.status()).body(Map.of("message", ex.getMessage()));
	}
}
