package ro.upt.laundry.core.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

record StudentProfileUpdate(@NotBlank @Size(max = 49) String firstName, @NotBlank @Size(max = 49) String lastName,
                            @Size(max = 100) String faculty, @Size(max = 100) String specialization,
                            @Size(max = 100) String academicYear, @Size(max = 100) String dorm,
                            @Size(max = 2_000_023) String photo) {}
