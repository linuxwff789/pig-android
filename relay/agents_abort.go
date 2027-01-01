package main

import "time"

func abortQueueable(typ string) bool {
	switch typ {
	case "prompt", "steer", "follow_up":
		return true
	}
	return false
}

func (s *session) abortDelay() time.Duration {
	if s.abortForceDelay > 0 {
		return s.abortForceDelay
	}
	return abortStopGrace
}

// ownsAgent reports whether a is still registered to this session (active or
// parked). A stale watchdog must not touch a process that was already replaced.
func (s *session) ownsAgent(a *agentProc) bool {
	if a == nil {
		return false
	}
	s.agentMu.Lock()
	defer s.agentMu.Unlock()
	if s.active == a {
		return true
	}
	for _, x := range s.agents {
		if x == a {
			return true
		}
	}
	return false
}

// queueAbortFrame holds prompt frames that arrive before pig confirms an abort.
// Forwarding them immediately fails with "Agent is already processing" (or,
// when pig is wedged, disappears into its dead stdin). They are replayed when
// the abort settles.
func (s *session) queueAbortFrame(a *agentProc, line []byte, typ string, id any, sessionPath string) bool {
	if a == nil || !abortQueueable(typ) {
		return false
	}
	a.abortMu.Lock()
	defer a.abortMu.Unlock()
	if !a.abortPending {
		return false
	}
	a.abortQueue = append(a.abortQueue, queuedAgentFrame{
		line:        append([]byte(nil), line...),
		typ:         typ,
		id:          id,
		sessionPath: sessionPath,
	})
	return true
}

// startAbortWatch arms the abort watchdog for a. It is disarmed by pig's
// response to the abort; if that never comes, abortWatchExpired stops pig.
func (s *session) startAbortWatch(a *agentProc, id any) {
	if a == nil {
		return
	}
	a.abortMu.Lock()
	a.abortPending = true
	a.abortID = id
	a.abortSeq++
	seq := a.abortSeq
	if a.abortTimer != nil {
		a.abortTimer.Stop()
	}
	a.abortTimer = time.AfterFunc(s.abortDelay(), func() {
		s.abortWatchExpired(a, seq)
	})
	a.abortMu.Unlock()
}

// dropAbort cancels the watchdog and discards anything waiting on it.
func (s *session) dropAbort(a *agentProc) {
	if a == nil {
		return
	}
	a.abortMu.Lock()
	if a.abortTimer != nil {
		a.abortTimer.Stop()
		a.abortTimer = nil
	}
	a.abortPending = false
	a.abortID = nil
	a.abortQueue = nil
	a.abortSeq++
	a.abortMu.Unlock()
}

// finishAbort handles pig's acknowledgement of an abort: the watchdog is
// disarmed and prompts typed while stopping are delivered to the idle agent.
func (s *session) finishAbort(a *agentProc) {
	if a == nil {
		return
	}
	active := s.isActive(a)
	a.abortMu.Lock()
	a.abortPending = false
	a.abortID = nil
	if a.abortTimer != nil {
		a.abortTimer.Stop()
		a.abortTimer = nil
	}
	a.abortSeq++
	queued := a.abortQueue
	a.abortQueue = nil
	a.abortMu.Unlock()
	if active {
		s.replayAbortQueue(queued)
	}
}

func (s *session) replayAbortQueue(frames []queuedAgentFrame) {
	for _, f := range frames {
		// A session switch while stopping means these prompts belonged to the
		// conversation the user left; do not run them against the new one.
		if f.sessionPath != "" && s.activePathValue() != f.sessionPath {
			continue
		}
		s.handleAgentFrame(f.line, f.typ, f.id, f.sessionPath)
	}
}

// abortWatchExpired stops a pig that did not answer abort. The app's stop
// button has no other way out of a deadlocked agent, and the next prompt
// reopens the same session file in a fresh process.
func (s *session) abortWatchExpired(a *agentProc, seq uint64) {
	a.abortMu.Lock()
	if !a.abortPending || a.abortSeq != seq {
		a.abortMu.Unlock()
		return
	}
	id := a.abortID
	a.abortPending = false
	a.abortID = nil
	if a.abortTimer != nil {
		a.abortTimer.Stop()
		a.abortTimer = nil
	}
	a.abortSeq++
	queued := a.abortQueue
	a.abortQueue = nil
	a.abortMu.Unlock()
	if !s.ownsAgent(a) {
		return
	}
	active := s.isActive(a)
	pid := 0
	if a.pig != nil && a.pig.cmd != nil && a.pig.cmd.Process != nil {
		pid = a.pig.cmd.Process.Pid
	}
	logf("abort watchdog stopping wedged pig after %s (pid=%d path=%q)", s.abortDelay(), pid, s.agentPath(a))
	s.stopAgent(a)
	if !active {
		// The user switched away while the abort was pending: stop the parked
		// process, but do not feed its terminal frames to another session.
		return
	}
	_ = s.send(frame{"type": "agent_end"})
	_ = s.send(frame{"type": "agent_settled", "aborted": true})
	if id != nil {
		_ = s.send(frame{"type": "response", "id": id, "command": "abort", "success": true, "data": frame{}})
	} else {
		_ = s.send(frame{"type": "response", "command": "abort", "success": true, "data": frame{}})
	}
	s.replayAbortQueue(queued)
}
