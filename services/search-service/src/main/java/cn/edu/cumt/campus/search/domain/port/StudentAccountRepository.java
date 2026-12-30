package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;
import cn.edu.cumt.campus.search.domain.model.student.StudentCredential;

import java.time.Instant;
import java.util.Optional;

public interface StudentAccountRepository {

    Optional<StudentCredential> findByStudentNo(String studentNo);

    Optional<StudentAccount> findById(String userId);

    void insert(StudentAccount account, String passwordHash);

    void updateProfile(String userId, String name, String avatar, Instant updatedAt);
}