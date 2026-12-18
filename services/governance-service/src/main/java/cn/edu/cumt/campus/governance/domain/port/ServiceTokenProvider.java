package cn.edu.cumt.campus.governance.domain.port;

import java.util.Optional;

public interface ServiceTokenProvider {

    Optional<String> token();
}
