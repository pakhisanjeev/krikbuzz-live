package com.krikbuzz.live.cricket;

import java.util.List;
import java.util.Map;

public final class Teams {

    public record PlayerSpec(String name, String role) {
    }

    public record TeamSpec(
            String code,
            String name,
            String shortName,
            String color,
            List<PlayerSpec> players,
            List<String> bowlers
    ) {
    }

    public static final TeamSpec MUM = new TeamSpec(
            "MUM",
            "Mumbai Strikers",
            "Mumbai",
            "#0B63CE",
            List.of(
                    new PlayerSpec("R. Sharma", "BAT"),
                    new PlayerSpec("I. Kishan", "WK"),
                    new PlayerSpec("S. Yadav", "BAT"),
                    new PlayerSpec("T. Varma", "BAT"),
                    new PlayerSpec("H. Pandya", "AR"),
                    new PlayerSpec("T. David", "BAT"),
                    new PlayerSpec("N. Wadhera", "BAT"),
                    new PlayerSpec("P. Chawla", "BOWL"),
                    new PlayerSpec("J. Bumrah", "BOWL"),
                    new PlayerSpec("T. Boult", "BOWL"),
                    new PlayerSpec("G. Coetzee", "BOWL")
            ),
            List.of("J. Bumrah", "T. Boult", "G. Coetzee", "H. Pandya", "P. Chawla")
    );

    public static final TeamSpec CHE = new TeamSpec(
            "CHE",
            "Chennai Royals",
            "Chennai",
            "#E6B800",
            List.of(
                    new PlayerSpec("R. Gaikwad", "BAT"),
                    new PlayerSpec("D. Conway", "BAT"),
                    new PlayerSpec("A. Rahane", "BAT"),
                    new PlayerSpec("S. Dube", "AR"),
                    new PlayerSpec("R. Jadeja", "AR"),
                    new PlayerSpec("M.S. Dhoni", "WK"),
                    new PlayerSpec("D. Mitchell", "AR"),
                    new PlayerSpec("S. Thakur", "BOWL"),
                    new PlayerSpec("D. Chahar", "BOWL"),
                    new PlayerSpec("M. Pathirana", "BOWL"),
                    new PlayerSpec("M. Santner", "BOWL")
            ),
            List.of("D. Chahar", "S. Thakur", "R. Jadeja", "M. Santner", "M. Pathirana")
    );

    public static final TeamSpec IND = new TeamSpec(
            "IND",
            "India XI",
            "India",
            "#1D4ED8",
            List.of(
                    new PlayerSpec("Y. Jaiswal", "BAT"),
                    new PlayerSpec("S. Gill", "BAT"),
                    new PlayerSpec("V. Kohli", "BAT"),
                    new PlayerSpec("S. Yadav", "BAT"),
                    new PlayerSpec("R. Pant", "WK"),
                    new PlayerSpec("H. Pandya", "AR"),
                    new PlayerSpec("A. Patel", "AR"),
                    new PlayerSpec("R. Jadeja", "AR"),
                    new PlayerSpec("K. Yadav", "BOWL"),
                    new PlayerSpec("J. Bumrah", "BOWL"),
                    new PlayerSpec("A. Singh", "BOWL")
            ),
            List.of("J. Bumrah", "A. Singh", "H. Pandya", "A. Patel", "K. Yadav")
    );

    public static final TeamSpec AUS = new TeamSpec(
            "AUS",
            "Australia XI",
            "Australia",
            "#CA8A04",
            List.of(
                    new PlayerSpec("T. Head", "BAT"),
                    new PlayerSpec("M. Marsh", "AR"),
                    new PlayerSpec("S. Smith", "BAT"),
                    new PlayerSpec("G. Maxwell", "AR"),
                    new PlayerSpec("M. Stoinis", "AR"),
                    new PlayerSpec("J. Inglis", "WK"),
                    new PlayerSpec("T. David", "BAT"),
                    new PlayerSpec("P. Cummins", "BOWL"),
                    new PlayerSpec("M. Starc", "BOWL"),
                    new PlayerSpec("J. Hazlewood", "BOWL"),
                    new PlayerSpec("A. Zampa", "BOWL")
            ),
            List.of("M. Starc", "J. Hazlewood", "P. Cummins", "A. Zampa", "G. Maxwell")
    );

    public static final Map<String, TeamSpec> ALL = Map.of(
            MUM.code(), MUM,
            CHE.code(), CHE,
            IND.code(), IND,
            AUS.code(), AUS
    );

    private Teams() {
    }
}
