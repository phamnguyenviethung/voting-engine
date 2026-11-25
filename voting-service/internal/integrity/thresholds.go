package integrity

import "time"

// Thresholds tune the detectors. The defaults favor few, strong cases: a case costs a reviewer's time, and a fan
// club voting together from one office or one carrier NAT must not drown the queue.
type Thresholds struct {
	NetworkMinActors   int     // distinct actors on one network
	NetworkMinShare    float64 // share of the network's points going to its top candidate
	IntervalMinGaps    int     // gaps between an actor's votes (votes - 1)
	IntervalMinMeanGap time.Duration
	IntervalMaxCV      float64 // stddev / mean of the gaps
	CohortMinAccounts  int
	CohortBucket       time.Duration // accounts registered in the same bucket form a cohort
	CohortMaxAgeAtVote time.Duration // first vote at most this long after registration
	CohortMinShare     float64
	SpikeWindowPoints  int     // windows with fewer points are ignored
	SpikeMinWindows    int     // a candidate needs this many windows for a baseline
	SpikeMinLift       float64 // share above the candidate's median share
	SpikeMinZ          float64 // robust z-score: (share - median) / (1.4826 * MAD)
	HostingMinActors   int     // distinct actors voting from one hosting ASN
}

// DefaultThresholds are the values used unless configured otherwise.
func DefaultThresholds() Thresholds {
	return Thresholds{
		NetworkMinActors: 10, NetworkMinShare: 0.9,
		IntervalMinGaps: 9, IntervalMinMeanGap: 5 * time.Second, IntervalMaxCV: 0.1,
		CohortMinAccounts: 10, CohortBucket: 10 * time.Minute, CohortMaxAgeAtVote: time.Hour, CohortMinShare: 0.9,
		SpikeWindowPoints: 50, SpikeMinWindows: 6, SpikeMinLift: 0.2, SpikeMinZ: 5,
		HostingMinActors: 3,
	}
}
