package storage

import "testing"

func TestGeoDirect(t *testing.T) {
	cases := []struct {
		mode   string
		looked bool
		inArea bool
		want   bool
	}{
		{GeoGlobal, true, true, false},
		{GeoLocal, false, false, true},
		{GeoBypass, true, true, true},
		{GeoBypass, true, false, false},
		{GeoBypass, false, true, false},
		{GeoSelected, true, false, true},
		{GeoSelected, true, true, false},
		{GeoSelected, false, false, false},
	}
	for _, c := range cases {
		got := GeoDirect(c.mode, c.looked, c.inArea)
		if got != c.want {
			t.Errorf("%s looked %v inArea %v: got %v, want %v", c.mode, c.looked, c.inArea, got, c.want)
		}
	}
}
