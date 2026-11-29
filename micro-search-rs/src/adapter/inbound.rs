pub(crate) mod http;
pub(crate) mod rabbit;

use super::outbound::{broker::Broker, meili::Meili, redis::Store};
type SearchService = crate::application::Search<Meili, Store, Broker>;
