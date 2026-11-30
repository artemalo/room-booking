package ru.piaois.rooms.booking;

import ru.piaois.rooms.storage.Database;
import java.sql.*;
import java.time.*;
import java.util.*;
import static ru.piaois.rooms.booking.BookingService.*;

/** Слой доступа к аудиториям, документам и броням. */
final class JdbcBookingStore {
    private final Database db;
    JdbcBookingStore(Database db) { this.db=db; }
    private static RuntimeException failure(SQLException e) { return new IllegalStateException("Ошибка базы данных",e); }
    private static Instant time(ResultSet r,String name) throws SQLException { return r.getObject(name,OffsetDateTime.class).toInstant(); }
    private static void instant(PreparedStatement s,int i,Instant value) throws SQLException { s.setObject(i,value.atOffset(ZoneOffset.UTC)); }
    private static Booking booking(ResultSet r) throws SQLException {
        return new Booking(r.getLong("id"),r.getLong("owner_id"),r.getLong("room_id"),time(r,"start_at"),time(r,"end_at"),r.getInt("participants"),r.getString("purpose"),Status.valueOf(r.getString("status")));
    }
    List<Room> rooms() {
        try(var c=db.open();var s=c.prepareStatement("SELECT id,name,capacity,active FROM room ORDER BY id");var r=s.executeQuery()) {
            List<Room> result=new ArrayList<>();while(r.next()) result.add(new Room(r.getLong(1),r.getString(2),r.getInt(3),r.getBoolean(4)));return result;
        } catch(SQLException e){throw failure(e);}
    }
    List<SearchResult> documents(DemoUsers.User u,String query) {
        try(var c=db.open();var s=c.prepareStatement("SELECT id,title,source,content FROM document WHERE (visibility='READER' OR ?='MEMBER') AND position(lower(?) in lower(title || ' ' || content))>0 ORDER BY id")) {
            s.setString(1,u.role().name());s.setString(2,query.strip());try(var r=s.executeQuery()){List<SearchResult> out=new ArrayList<>();while(r.next())out.add(new SearchResult(r.getLong(1),r.getString(2),r.getString(3),r.getString(4)));return out;}
        } catch(SQLException e){throw failure(e);}
    }
    List<Room> available(Instant start,Instant end,int participants) {
        String sql="SELECT r.id,r.name,r.capacity,r.active FROM room r WHERE r.active AND r.capacity>=? AND NOT EXISTS (SELECT 1 FROM booking b WHERE b.room_id=r.id AND b.status='ACTIVE' AND b.start_at<? AND b.end_at>?) ORDER BY r.id";
        try(var c=db.open();var s=c.prepareStatement(sql)) {s.setInt(1,participants);instant(s,2,end);instant(s,3,start);try(var r=s.executeQuery()){List<Room> out=new ArrayList<>();while(r.next())out.add(new Room(r.getLong(1),r.getString(2),r.getInt(3),r.getBoolean(4)));return out;}}
        catch(SQLException e){throw failure(e);}
    }
    Booking create(DemoUsers.User user,BookingRequest request) {
        try(var c=db.open()) {
            c.setAutoCommit(false);
            try {
                try(var s=c.prepareStatement("SELECT active,capacity FROM room WHERE id=? FOR UPDATE")) {
                    s.setLong(1,request.roomId());try(var r=s.executeQuery()){
                        if(!r.next())throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND,"Аудитория не найдена");
                        if(!r.getBoolean(1)||r.getInt(2)<request.participants())throw new IllegalArgumentException("Аудитория недоступна или недостаточно мест");
                    }
                }
                try(var s=c.prepareStatement("SELECT 1 FROM booking WHERE room_id=? AND status='ACTIVE' AND start_at<? AND end_at>?")) {
                    s.setLong(1,request.roomId());instant(s,2,request.end());instant(s,3,request.start());try(var r=s.executeQuery()){if(r.next())throw new IllegalStateException("Интервал уже занят");}
                }
                Booking result;
                try(var s=c.prepareStatement("INSERT INTO booking(owner_id,room_id,start_at,end_at,participants,purpose,status) VALUES (?,?,?,?,?,?,'ACTIVE') RETURNING *")) {
                    s.setLong(1,user.id());s.setLong(2,request.roomId());instant(s,3,request.start());instant(s,4,request.end());s.setInt(5,request.participants());s.setString(6,request.purpose().strip());try(var r=s.executeQuery()){r.next();result=booking(r);}
                }
                c.commit();return result;
            } catch(SQLException|RuntimeException e){c.rollback();throw e;}
        } catch(SQLException e){throw failure(e);}
    }
    Booking cancel(DemoUsers.User user,long id) {
        try(var c=db.open()){c.setAutoCommit(false);try {
            Booking old;try(var s=c.prepareStatement("SELECT * FROM booking WHERE id=? FOR UPDATE")){s.setLong(1,id);try(var r=s.executeQuery()){if(!r.next())throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND,"Бронь не найдена");old=booking(r);}}
            if(old.ownerId()!=user.id())throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,"Можно отменить только собственную бронь");
            if(old.status()!=Status.ACTIVE)throw new IllegalStateException("Бронь уже отменена");
            try(var s=c.prepareStatement("UPDATE booking SET status='CANCELLED' WHERE id=? RETURNING *")){s.setLong(1,id);try(var r=s.executeQuery()){r.next();Booking result=booking(r);c.commit();return result;}}
        } catch(SQLException|RuntimeException e){c.rollback();throw e;}}catch(SQLException e){throw failure(e);}
    }
    List<Booking> own(long userId) {
        try(var c=db.open();var s=c.prepareStatement("SELECT * FROM booking WHERE owner_id=? ORDER BY id")){s.setLong(1,userId);try(var r=s.executeQuery()){List<Booking> out=new ArrayList<>();while(r.next())out.add(booking(r));return out;}}catch(SQLException e){throw failure(e);}
    }
}
