package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.StudentPrincipal;

public interface StudentAuthenticator {

    StudentPrincipal authenticate(String authorizationHeader);
}
