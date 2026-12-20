package com.relicbound.tournament;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that tournament SIGNUP participants are treated as regular
 * survival players and only become match-locked once the tournament is RUNNING
 * (or VOTING).
 */
class TournamentSignupAccessTest {

    @Test
    void signupParticipantsAreNotLiveTournamentParticipants() throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        Method allocate = unsafeClass.getMethod("allocateInstance", Class.class);
        TournamentManager manager = (TournamentManager) allocate.invoke(unsafe, TournamentManager.class);

        UUID id = UUID.randomUUID();
        Set<UUID> participants = new LinkedHashSet<>();
        participants.add(id);

        Field participantsField = TournamentManager.class.getDeclaredField("participants");
        participantsField.setAccessible(true);
        participantsField.set(manager, participants);

        Field phaseField = TournamentManager.class.getDeclaredField("phase");
        phaseField.setAccessible(true);
        Class<?> phaseClass = Class.forName("com.relicbound.tournament.TournamentManager$Phase");
        Object signup = Enum.valueOf((Class<? extends Enum>) phaseClass, "SIGNUP");
        Object running = Enum.valueOf((Class<? extends Enum>) phaseClass, "RUNNING");
        Object voting = Enum.valueOf((Class<? extends Enum>) phaseClass, "VOTING");

        Field modeField = TournamentManager.class.getDeclaredField("mode");
        modeField.setAccessible(true);
        Class<?> modeClass = TournamentManager.class.getDeclaredClasses()[0];
        // Resolve the Mode enum explicitly rather than relying on inner-class order.
        modeClass = Class.forName("com.relicbound.tournament.TournamentManager$Mode");
        Object build = Enum.valueOf((Class<? extends Enum>) modeClass, "BUILD");

        phaseField.set(manager, signup);
        modeField.set(manager, build);
        assertTrue(manager.isParticipant(id), "players remain signed up during SIGNUP");
        assertFalse(manager.isInLiveTournament(id), "SIGNUP is not a live tournament match");
        assertFalse(manager.isInLiveBuildChallenge(id), "SIGNUP is not a live Build match");
        assertFalse(manager.isInLiveTournament(UUID.randomUUID()), "non-participants are never live");

        phaseField.set(manager, running);
        assertTrue(manager.isInLiveTournament(id), "RUNNING participants are live");
        assertTrue(manager.isInLiveBuildChallenge(id), "Build participants are live during RUNNING");

        phaseField.set(manager, voting);
        assertTrue(manager.isInLiveTournament(id), "VOTING participants are still live");
        assertTrue(manager.isInLiveBuildChallenge(id), "Build participants are live during VOTING");
    }
}
