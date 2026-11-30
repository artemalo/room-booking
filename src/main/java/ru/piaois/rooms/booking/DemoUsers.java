package ru.piaois.rooms.booking;

import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class DemoUsers {
    public enum Role { READER, MEMBER }
    public record User(long id, String login, Role role) {}
    private record Account(User user, byte[] salt, byte[] hash) {}
    private final Map<String, Account> accounts = new HashMap<>();
    private ru.piaois.rooms.storage.Database database;
    public DemoUsers() {
        add(new User(1, "reader", Role.READER), "reader");
        add(new User(2, "member", Role.MEMBER), "member");
    }
    @org.springframework.beans.factory.annotation.Autowired
    public DemoUsers(java.util.Optional<ru.piaois.rooms.storage.Database> database) {
        this();
        this.database = database.orElse(null);
        if (this.database != null) {
            try (var c = this.database.open(); var s = c.prepareStatement("INSERT INTO app_user(id,login,role,salt,password_hash) VALUES (?,?,?,?,?) ON CONFLICT (id) DO NOTHING")) {
                c.setAutoCommit(false);
                boolean newMember = false;
                for (Account account : accounts.values()) {
                    s.setLong(1, account.user.id()); s.setString(2, account.user.login()); s.setString(3, account.user.role().name());
                    s.setBytes(4, account.salt); s.setBytes(5, account.hash); int inserted=s.executeUpdate();
                    if (account.user.id()==2 && inserted==1) newMember=true;
                }
                if (newMember) try (var seed=c.createStatement()) {
                    seed.executeUpdate("INSERT INTO booking(id,owner_id,room_id,start_at,end_at,participants,purpose,status) VALUES (1,2,1,'2026-10-15T10:00:00Z','2026-10-15T11:00:00Z',10,'Учебное занятие','ACTIVE'), (2,2,2,'2026-10-15T11:00:00Z','2026-10-15T12:00:00Z',15,'Семинар','ACTIVE')");
                }
                c.commit();
            } catch (java.sql.SQLException ex) { throw new IllegalStateException("Не удалось подготовить пользователей", ex); }
        }
    }
    private void add(User user, String password) {
        byte[] salt = new byte[16]; new java.security.SecureRandom().nextBytes(salt);
        accounts.put(user.login(), new Account(user, salt, hash(password, salt)));
    }
    private static byte[] hash(String password, byte[] salt) {
        var spec = new PBEKeySpec(password.toCharArray(), salt, 210000, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch (java.security.GeneralSecurityException ex) { throw new IllegalStateException("Password hashing unavailable", ex); }
        finally { spec.clearPassword(); }
    }
    public User authenticate(String header) {
        try {
            if (header == null || !header.startsWith("Basic ")) throw new IllegalArgumentException();
            String decoded = new String(Base64.getDecoder().decode(header.substring(6)), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon < 0) throw new IllegalArgumentException();
            Account account = database == null ? accounts.get(decoded.substring(0, colon)) : load(decoded.substring(0, colon));
            if (account != null && MessageDigest.isEqual(account.hash(), hash(decoded.substring(colon + 1), account.salt()))) return account.user();
        } catch (IllegalArgumentException ignored) { }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Нужны верные логин и пароль");
    }
    private Account load(String login) {
        try (var c=database.open(); var s=c.prepareStatement("SELECT id,login,role,salt,password_hash FROM app_user WHERE login=?")) {
            s.setString(1,login);
            try (var r=s.executeQuery()) { return r.next() ? new Account(new User(r.getLong(1),r.getString(2),Role.valueOf(r.getString(3))),r.getBytes(4),r.getBytes(5)) : null; }
        } catch (java.sql.SQLException e) { throw new IllegalStateException("Не удалось прочитать пользователя", e); }
    }
}
