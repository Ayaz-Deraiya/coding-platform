// Private invitation links only need the candidate client.
if (location.pathname === '/interview' && location.hash.length > 1) {
  void import('./interviewEntry');
} else {
  void import('./main');
}
