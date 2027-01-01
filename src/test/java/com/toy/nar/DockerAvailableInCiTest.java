package com.toy.nar;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.testcontainers.DockerClientFactory;

/**
 * MySQL 통합 테스트는 {@code @Testcontainers(disabledWithoutDocker = true)} 라 Docker 를 못 쓰면
 * 조용히 건너뛴다. 개발자 PC 에서는 그게 맞지만 CI 에서는 DB 테스트가 통째로 빠진 채 초록불이 된다.
 * CI(GitHub Actions 가 {@code CI=true} 를 넣는다)에서만 같은 판정을 실패로 바꾼다.
 */
@EnabledIfEnvironmentVariable(named = "CI", matches = "true")
class DockerAvailableInCiTest {

	@Test
	void CI_에서는_Testcontainers_가_Docker_를_쓸_수_있어야_한다() {
		assertThat(DockerClientFactory.instance().isDockerAvailable())
				.as("Testcontainers 가 Docker 에 연결하지 못했다. 이 상태면 MySQL 통합 테스트가 전부 건너뛰어진다")
				.isTrue();
	}
}
