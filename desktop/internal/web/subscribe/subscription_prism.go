package subscribe

import (
	"desktop/internal/storage"
	"encoding/json"
	"fmt"
)

func subscriptionParsePrism(text string) ([]storage.ServerEntry, error) {
	var servers []storage.ServerEntry
	if err := json.Unmarshal([]byte(text), &servers); err != nil {
		return nil, fmt.Errorf("invalid prism json: %w", err)
	}
	if len(servers) == 0 {
		return nil, fmt.Errorf("empty prism nodes")
	}
	for i := range servers {
		servers[i].Protocol = storage.NormalizeProtocol(servers[i].Protocol)
	}
	return servers, nil
}
