package ro.upt.laundry.core.model;

import jakarta.persistence.*;

@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;
    private String email;
    private String username;
    private String firstName;
    private String lastName;
    private String faculty;
    private String specialization;
    private String academicYear;
    private String dorm;
    private String photo;
    private String passwordHash;
    private boolean localDemo;

    @Enumerated(EnumType.STRING)
    private UserRole role;

    protected User() {}

    public static User student(String firstName, String lastName, String email, String passwordHash) {
        User user = new User();
        user.setNames(firstName, lastName);
        user.email = email;
        user.passwordHash = passwordHash;
        user.role = UserRole.STUDENT;
        return user;
    }

    public void editStudentProfile(String firstName, String lastName, String faculty, String specialization,
                                   String academicYear, String dorm, String photo) {
        setNames(firstName, lastName);
        this.faculty = faculty;
        this.specialization = specialization;
        this.academicYear = academicYear;
        this.dorm = dorm;
        this.photo = photo;
    }

    private void setNames(String firstName, String lastName) {
        this.firstName = firstName;
        this.lastName = lastName;
        this.name = firstName + " " + lastName;
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public String getEmail() { return email; }
    public String getUsername() { return username; }
    public String getFirstName() { return firstName; }
    public String getLastName() { return lastName; }
    public String getFaculty() { return faculty; }
    public String getSpecialization() { return specialization; }
    public String getAcademicYear() { return academicYear; }
    public String getDorm() { return dorm; }
    public String getPhoto() { return photo; }
    public String getPasswordHash() { return passwordHash; }
    public boolean isLocalDemo() { return localDemo; }
    public UserRole getRole() { return role; }
}
