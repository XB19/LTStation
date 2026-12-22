package com.ltstation.center.sw.web;

import com.ltstation.center.security.PublicApi;
import com.ltstation.center.sw.hw.ReaderStatus;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Lecteur de cartes : état affiché en haut du logiciel et remise en marche sans le fermer. */
@RestController
@RequestMapping("/api/sw/reader")
@PublicApi
public class SwReaderController {

    @GetMapping
    public Map<String, Object> state(HttpSession session) {
        SwBootController.requireLogin(session);
        return view(ReaderStatus.get(), "");
    }

    @PostMapping("/reset")
    public Map<String, Object> reset(HttpSession session) {
        SwBootController.requireLogin(session);
        return view(ReaderStatus.reset(), "");
    }

    /** La question de Windows s'affiche sur ce PC : refusé depuis un autre poste. */
    @PostMapping("/repair")
    public Map<String, Object> repair(HttpSession session, HttpServletRequest request) throws java.net.UnknownHostException {
        SwBootController.requireLogin(session);
        if (!java.net.InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()) {
            return view(ReaderStatus.get(), "La réparation se fait depuis le PC où le lecteur est branché.");
        }
        String error = ReaderStatus.repair();
        return view(ReaderStatus.reset(), error);
    }

    private static Map<String, Object> view(ReaderStatus.State s, String error) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", s.state());
        m.put("text", s.text());
        m.put("restarts", s.restarts());
        m.put("error", error);
        return m;
    }
}
